# Casts, redundant-cast warnings, flow-sensitive narrowing, callable assignments, and array/Java field errors

References: BIP008 (casts, narrowing, callable types), BIP016 (effects), BIP020 (array members)

```babble
# babble preamble
def I1 = interface ( def a: fn (): int )
def I2 = interface ( def b: fn (): string )
def C = class (def x: int) implements I1 (
    def a = fn (): int -> ( this.x )
)
def C2 = class () implements I1 (
    def a = fn (): int -> ( 0 )
)
def D = class ()
def pickI1 = fn (flag: bool): I1 -> ( if flag then ( C(4) ) else ( C2() ) )
```

## Case 1

```babble
# skip interpreter-lean: unsupported: 'as'
def c = C(4)
def red1 = c as C
def red2 = 3 as int
assert(red1.x == 4)
assert(red2 == 3)
```

```diagnostic
warning[W0004]: Redundant cast: C
  --> <input>:12:12
   |
12 | def red1 = c as C
   |            ^^^^^^

warning[W0004]: Redundant cast: int
  --> <input>:13:12
   |
13 | def red2 = 3 as int
   |            ^^^^^^^^
```

## Case 2

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: unsupported: 'as'
# skip wasm: not portable: java.lang.Thread.getStackTrace
def i1 = pickI1(true)
def cBack = i1 as C
assert(cBack.x == 4)
def stack = java.lang.Thread.currentThread().getStackTrace()
assert(stack.size() > 0)
```

## Cross-interface cast I1 -> I2? is statically allowed, then fails at runtime on C

```babble
# skip interpreter-lean: expects a front-end error
def i1 = pickI1(true)
def bad = i1 as I2?
```

```error
Type error: expected I2?, got C
```

## Error: Type error: expected I1, got D

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def d = D()
def bad = d as I1
```

```diagnostic
error[E0201]: Type error: expected I1, got D
  --> <input>:12:11
   |
12 | def bad = d as I1
   |           ^
```

## Error: Type error: expected int, got string

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def bad = "x" as int
```

```diagnostic
error[E0201]: Type error: expected int, got string
  --> <input>:11:11
   |
11 | def bad = "x" as int
   |           ^^^
```

## Error: Type error: expected int, got Box

```babble
# skip interpreter-lean: expects a front-end error
def Box of T = class (def v: T)
def mix = fn (flag: bool) -> ( if flag then ( Box(1) ) else ( 2 ) )
def bad = mix(true) as int
```

```error
Type error: expected int, got Box
```

## Error: Type error: expected string, got int

```babble
# skip interpreter-lean: expects a front-end error
def mix = fn (flag: bool) -> ( if flag then ( 1 ) else ( "s" ) )
def bad = mix(true) as string
```

```error
Type error: expected string, got int
```

## Case 8

```babble
# skip interpreter-lean: unsupported: 'is'
def classify = fn (x: any?): string -> (
    if x is double then ( "d:" + (x + 1.0) )
    else if x is bool then ( "b:" + (not x) )
    else if x is any then ( "a" )
    else ( "null" )
)
assert(classify(2.5) == "d:3.5")
assert(classify(false) == "b:true")
assert(classify("hi") == "a")
assert(classify(null) == "null")
```

## Case 9

```babble
# skip interpreter-lean: unsupported: 'is'
def checkGuards = fn (flag: bool): int -> (
    def y: int | string = 10
    def ok1 = if (y is int) and (y > 5) then ( y + 1 ) else ( 0 )
    def z: int? = if flag then ( 7 ) else ( null )
    def early = fn (): int -> (
        if z == null or not flag then ( return -1 )
        z + 2
    )
    ok1 * 100 + early()
)
assert(checkGuards(true) == 1109)
assert(checkGuards(false) == 1099)
```

## Case 10

```babble
# skip interpreter-lean: unsupported: 'is'
def checkReassign = fn (flag: bool): bool -> (
    var w: int | string = 1
    def killedIf = if w is int then ( w = "s"; 1 ) else ( 0 )
    var k: int | string = 3
    if flag then ( k = "z" )
    killedIf == 1 and (k is string)
)
assert(checkReassign(true))
assert(not checkReassign(false))
```

## Case 11

```babble
# skip interpreter-lean: unsupported: 'is'
def checkClosure = fn (): int | string -> (
    var u = 2
    def closureKill = fn (): int | string -> ( u )
    if u is int then (
        def f = fn () -> ( u = 9 )
        f()
    )
    closureKill()
)
assert(checkClosure() == 9)
```

```diagnostic
warning[W0004]: Redundant type test: int is always int
  --> <input>:14:8
   |
14 |     if u is int then (
   |        ^^^^^^^^ always true
```

## Default for 'a' binds outer b, skipping the later parameter b in the same list

```babble
# skip verifier-lean: outside the fragment: default arguments
def b = 10
def f = fn (a: int = b, b: int = 1): int -> ( a + b )
assert(f() == 11)
```

## Case 13

```babble
# skip verifier-lean: Featherweight stuck on a call of a non-function
def Box = class (def v: int)
def apply = fn (x: int, func: fn (a: int): Box): int -> ( func(x).v )
def mk: fn (a: int): Box = Box
assert(apply(5, Box) == 5)
assert(mk(7).v == 7)
```

## Error: Type error: expected (v: int): Box, got class Box

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def Box = class (def v: int) ( def log = ( println(this.v); 1 ) )
def bad: fn (v: int): Box = Box
```

```diagnostic
error[E0201]: Type error: expected (v: int): Box, got class Box
  --> <input>:12:29
   |
12 | def bad: fn (v: int): Box = Box
   |          ---------------- expected type declared here
   |                             ^^^
```

## Error: Type error: expected (): int, got io (): int

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def p = fn io (): int -> ( println(1); 1 )
def f: fn (): int = p
```

```diagnostic
error[E0311]: Type error: expected (): int, got io (): int
  --> <input>:12:21
   |
12 | def f: fn (): int = p
   |                     ^
```

## Error: Type error: expected nothrow (): int, got io (): int

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def imp = fn io (): int -> ( println(1); 1 )
def bad: fn nothrow (): int = imp
```

```diagnostic
error[E0307]: Type error: expected nothrow (): int, got io (): int
  --> <input>:12:31
   |
12 | def bad: fn nothrow (): int = imp
   |                               ^^^
```

## Error: Type error: expected (): any?, got java.lang.System.gc

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: expects a front-end error
def bad: fn () = java.lang.System.gc
```

```diagnostic
error[E0201]: Type error: expected (): any?, got java.lang.System.gc
  --> <input>:11:18
   |
11 | def bad: fn () = java.lang.System.gc
   |          ----- expected type declared here
   |                  ^^^^^^^^^^^^^^^^^^^
```

## Error: Type error: expected (x: int): any?, got io (values: any?..., to:...

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def bad: fn (x: int) = print
```

```diagnostic
error[E0222]: Type error: expected (x: int): any?, got io threadsafe (values: any?..., to: java.lang.Appendable = ...): null
  --> <input>:11:24
   |
11 | def bad: fn (x: int) = print
   |                        ^^^^^
```

## Case 19

```babble
def Self = class () ( def v = this )
def c = Self()
assert(c.v == c)
```

## Error: No such field in array of java.lang.StackTraceElement?: length (use ...

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: expects a front-end error
def stack = java.lang.Thread.currentThread().getStackTrace()
stack.length = 5
```

```diagnostic
error[E0232]: No such field in array of java.lang.StackTraceElement?: length (use size())
  --> <input>:12:1
   |
12 | stack.length = 5
   | ^^^^^^^^^^^^^^^^
```

## Error: No such name in array of java.lang.StackTraceElement?: missing

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: expects a front-end error
def stack = java.lang.Thread.currentThread().getStackTrace()
def x = stack.missing
```

```diagnostic
error[E0232]: No such name in array of java.lang.StackTraceElement?: missing
  --> <input>:12:9
   |
12 | def x = stack.missing
   |         ^^^^^^^^^^^^^
```

## Error: Not a static field: java.awt.Point.x

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: expects a front-end error
def x = java.awt.Point.x
```

```diagnostic
error[E0201]: Not a static field: java.awt.Point.x
  --> <input>:11:9
   |
11 | def x = java.awt.Point.x
   |         ^^^^^^^^^^^^^^^^
```

## Error: Type error: expected string?, got (x: int): int

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: expects a front-end error
def st = java.io.StreamTokenizer(java.io.StringReader("a"))
st.sval = fn (x: int) -> ( x )
```

```diagnostic
error[E0201]: Type error: expected string?, got (x: int): int
  --> <input>:12:11
   |
12 | st.sval = fn (x: int) -> ( x )
   |           ^^^^^^^^^^^^^^^^^^^^
```

## Case 24

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: stuck: No such name: java
# skip wasm: not portable: java.lang.Thread
def r: shared fn () = fn () -> ( )
def holder = java.lang.Thread(r)
assert(not same(holder, null))
```

## Runtime cast mismatch on plain class reports Type error

```babble
# skip interpreter-lean: expects a front-end error
def Box = class (def s: string)
def castBox = fn (x: any): Box -> ( x as Box )
castBox("not a box")
```

```error
Type error: expected Box, got string
```

## Runtime cast of null to non-null plain class reports Type error

```babble
# skip interpreter-lean: expects a front-end error
def Box = class (def s: string)
def castBox = fn (x: any?): Box -> ( x as Box )
castBox(null)
```

```error
Type error: expected Box, got null
```
