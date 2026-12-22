# Undeclared names & Babble value axioms

Undeclared bare names are rejected at compile time across reads, assignments,
untaken branches, and functions. Read-only built-ins and Babble axioms cannot
be assigned to. Value axioms (`axiom name: T`) declare statically typed
external bindings (resolved at runtime from the host) with full type, effect,
ownership, and scoping checks.

```skip
interpreter-lean: expects a front-end error; unsupported: 'axiom'
```

## Undeclared name read at top level fails at compile time

```babble
# skip babblebabble: expects a front-end error
nosuch
```

```diagnostic
error[E0101]: No such name: nosuch
  --> <input>:1:1
   |
 1 | nosuch
   | ^^^^^^
```

## Undeclared name read in untaken branch fails at compile time

```babble
# skip babblebabble: expects a front-end error
if false then (
    nosuch
) else (
    1
)
```

```diagnostic
error[E0101]: No such name: nosuch
  --> <input>:2:5
   |
 2 |     nosuch
   |     ^^^^^^
```

## Undeclared name assignment fails at compile time

```babble
# skip babblebabble: expects a front-end error
zz = 3
```

```diagnostic
error[E0101]: No such name: zz
  --> <input>:1:1
   |
 1 | zz = 3
   | ^^
```

## Undeclared name compound assignment fails at compile time

```babble
# skip babblebabble: expects a front-end error
zz += 1
```

```diagnostic
error[E0101]: No such name: zz
  --> <input>:1:1
   |
 1 | zz += 1
   | ^^
```

## Undeclared name assignment inside untaken branch fails at compile time

```babble
# skip babblebabble: expects a front-end error
if false then (
    zz = 3
)
```

```diagnostic
error[E0101]: No such name: zz
  --> <input>:2:5
   |
 2 |     zz = 3
   |     ^^
```

## Assigning to built-in function fails at compile time

```babble
# skip babblebabble: expects a front-end error
println = 1
```

```diagnostic
error[E0103]: Cannot assign to def: println
  --> <input>:1:1
   |
 1 | println = 1
   | ^^^^^^^
```

## Assigning to built-in args fails at compile time

```babble
# skip babblebabble: expects a front-end error
args = list.of("a")
```

```diagnostic
error[E0103]: Cannot assign to def: args
  --> <input>:1:1
   |
 1 | args = list.of("a")
   | ^^^^
```

## Assigning to built-in STDOUT fails at compile time

```babble
# skip babblebabble: expects a front-end error
STDOUT = null
```

```diagnostic
error[E0103]: Cannot assign to def: STDOUT
  --> <input>:1:1
   |
 1 | STDOUT = null
   | ^^^^^^
```

## Assigning to Babble value axiom fails at compile time

```babble
# skip babblebabble: expects a front-end error
axiom count: int
count = 2
```

```diagnostic
error[E0501]: Cannot assign to axiom: count
  --> <input>:2:1
   |
 2 | count = 2
   | ^^^^^
```

## Assigning to Babble function axiom fails at compile time

```babble
# skip babblebabble: expects a front-end error
axiom hostFn: fn (): int
hostFn = fn () -> ( 1 )
```

```diagnostic
error[E0501]: Cannot assign to axiom: hostFn
  --> <input>:2:1
   |
 2 | hostFn = fn () -> ( 1 )
   | ^^^^^^
```

## Value axiom enforces its static type at compile time

```babble
# skip babblebabble: expects a front-end error
axiom start: int
if false then (
    start + "bad"
)
```

```diagnostic
error[E0208]: Not a number: "bad"
  --> <input>:3:13
   |
 3 |     start + "bad"
   |             ^^^^^
```

## Value axiom missing at runtime fails with No such name

```babble
axiom ghostVal: int
ghostVal + 1
```

```error
No such name: ghostVal
```

## Value axiom evaluates to null and supports scalar and collection types

```babble
def r: any? = axiom n: int
assert(r == null)
axiom label: string?
axiom xs: list of int
axiom fxs: shared list of int
axiom m: map of (string, int)
def check = fn volatile (): int -> (
    if false then (
        def l = label
        def s = if l != null then ( l ) else ( "" )
        n + xs.get(0) + fxs.get(0) + m.size() + s.length()
    ) else ( 42 )
)
assert(check() == 42)
```

## Value axiom supports unions and nullable function types

```babble
axiom u: int | string
axiom cb: (fn (int): int)?
def check = fn volatile (): int -> (
    if false then (
        def n = match u case def i: int then ( i ) case def s: string then ( s.length() )
        def f = cb
        n + (if f != null then ( f(1) ) else ( 0 ))
    ) else ( 7 )
)
assert(check() == 7)
```

## Value axiom supports intersection types

```babble
def A = interface ( def a: fn (): int )
def B = interface ( def b: fn (): string )
axiom ab: A & B
def check = fn volatile (): int -> (
    if false then ( ab.a() + ab.b().length() ) else ( 8 )
)
assert(check() == 8)
```

## Value axiom supports overload, null, any, and any?

```babble
axiom ov: overload (fn (int): int, fn (string): string)
axiom nothingVal: null
axiom anyVal: any
axiom optAny: any?
def check = fn volatile (): int -> (
    if false then (
        def z: null = nothingVal
        discard(z); discard(anyVal); discard(optAny)
        ov(1) + ov("x").length()
    ) else ( 9 )
)
assert(check() == 9)
```

## Value axiom is lexically scoped and shadowed by inner def

```babble
def inside = (
    axiom scopedVal: int
    def shadowed = (
        def scopedVal = "local"
        scopedVal.length()
    )
    if false then (
        scopedVal + 1
    ) else (
        shadowed
    )
)
assert(inside == 5)
```

## Value axiom is not visible outside its block

```babble
# skip babblebabble: expects a front-end error
(
    axiom innerOnly: int
    discard(1)
)
innerOnly
```

```diagnostic
error[E0101]: No such name: innerOnly
  --> <input>:5:1
   |
 5 | innerOnly
   | ^^^^^^^^^
```

## Value axiom cannot be exported

```babble
# skip babblebabble: expects a front-end error
export axiom badExport: int
```

```diagnostic
error[E0111]: Axiom about a Babble name cannot be exported: badExport
  --> <input>:1:1
   |
 1 | export axiom badExport: int
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Value axiom cannot declare type parameters

```babble
# skip babblebabble: expects a front-end error
axiom badGeneric of T: int
```

```diagnostic
error[E0501]: Value axiom cannot declare type parameters: badGeneric
  --> <input>:1:21
   |
 1 | axiom badGeneric of T: int
   |                     ^
```

## Value axiom must target a single Babble name

```babble
# skip babblebabble: expects a front-end error
axiom java.lang.System.out: java.io.PrintStream
```

```diagnostic
error[E0501]: Value axiom must target a Babble name: java.lang.System.out
  --> <input>:1:7
   |
 1 | axiom java.lang.System.out: java.io.PrintStream
   |       ^^^^^^^^^^^^^^^^^^^^
```

## Class axiom member cannot use a value type

```babble
# skip babblebabble: expects a front-end error
axiom java.lang.String: class (
    def x: int
)
```

```diagnostic
error[E0501]: Axiom member must be a function type: x
  --> <input>:2:5
   |
 2 |     def x: int
   |     ^^^^^^^^^^
```

## Value axiom rejects unknown type name

```babble
# skip babblebabble: expects a front-end error
axiom bad: NoSuchType
```

```diagnostic
error[E0203]: Unknown type: NoSuchType
  --> <input>:1:12
   |
 1 | axiom bad: NoSuchType
   |            ^^^^^^^^^^
```

## Mutable value axiom cannot be read in a pure function

```babble
# skip babblebabble: expects a front-end error
axiom xs: mut list of int
def readFirst = fn (): int -> ( xs.get(0) )
discard(readFirst)
```

```diagnostic
error[E0302]: Function readFirst violates deterministic guarantee: mark function as volatile (or io)
  --> <input>:2:17
   |
 2 | def readFirst = fn (): int -> ( xs.get(0) )
   |                 ^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Mutable value axiom cannot be mutated in a pure function

```babble
# skip babblebabble: expects a front-end error
axiom xs: mut list of int
def push = fn (): bool -> ( xs.add(1) )
discard(push)
```

```diagnostic
error[E0301]: Function push violates pure guarantee (performs I/O or external mutation): mark function as io
  --> <input>:2:12
   |
 2 | def push = fn (): bool -> ( xs.add(1) )
   |            ^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0301]: Cannot mutate external object in pure function (mut Java method xs.add): mark function as io
  --> <input>:2:29
   |
 2 | def push = fn (): bool -> ( xs.add(1) )
   |                             ^^^^^^^^^
```

## Mutable value axiom cannot be frozen

```babble
# skip babblebabble: expects a front-end error
axiom xs: mut list of int
def f = fn io () -> ( freeze(xs) )
discard(f)
```

```diagnostic
error[E0312]: Cannot freeze mut shared value: value must be mut unique
  --> <input>:2:30
   |
 2 | def f = fn io () -> ( freeze(xs) )
   |                              ^^
```

## Deeply immutable and const shared value axioms are deterministic in pure functions

```babble
axiom n: int
axiom frozenXs: shared list of int
def pureRead = fn (): int -> ( n + frozenXs.get(0) )
if false then (
    discard(pureRead())
)
assert(true)
```

## Value axiom read cannot satisfy nothrow due to boundary check

```babble
# skip babblebabble: expects a front-end error
axiom n: int
def f = fn nothrow (): int -> ( n )
discard(f)
```

```diagnostic
error[E0307]: Function f declared nothrow violates nothrow guarantee
  --> <input>:2:9
   |
 2 | def f = fn nothrow (): int -> ( n )
   |         ^^^^^^^^^^^^^^^^^^^^^^^^^^^
```
