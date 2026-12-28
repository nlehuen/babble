# Interfaces, inheritance, Java interface bridges, and scope/type validation errors

References: BIP002 (interfaces, classes, records, super), BIP005 (cross-module interfaces)
Targets: BlockScopes, TypeChecks, BabbleInterface, BabbleInstance, BabbleType, Supers

```babble
# babble module=iface_mod.ba
export def MI = interface (
    def tag: fn (): string
    def sharedTag = fn (): string -> ( "mod:" + this.tag() )
)
export def PI = interface (
    def code: fn (): int
)
```

## Module-exported and aliased interfaces on one class

```babble
# skip interpreter-lean: virtual modules
def m = import("iface_mod.ba")
def AliasMI = m.MI
def C = class (def n: int) implements AliasMI, m.PI (
    def tag = fn (): string -> ( "m" + this.n )
    def code = fn (): int -> ( this.n * 10 )
)
def c = C(3)
def mi: m.MI = c
def pi: m.PI = c
assert(mi.sharedTag() == "mod:m3" and pi.code() == 30)
assert(c is m.MI and c is AliasMI)
```

```diagnostic
warning[W0004]: Redundant type test: C is always MI
  --> <input>:11:8
   |
11 | assert(c is m.MI and c is AliasMI)
   |        ^^^^^^^^^ always true

warning[W0004]: Redundant type test: C is always MI
  --> <input>:11:22
   |
11 | assert(c is m.MI and c is AliasMI)
   |                      ^^^^^^^^^^^^ always true
```

## Local interface combined with a module-exported interface

```babble
# skip interpreter-lean: virtual modules
def m = import("iface_mod.ba")
def LocalI = interface ( def ping = fn (): int -> ( 7 ) )
def C = class (def n: int) implements m.PI, LocalI (
    def code = fn (): int -> ( this.n * 10 )
)
def c = C(3)
def li: LocalI = c
assert(li.ping() == 7 and c.code() == 30 and c is LocalI)
```

```diagnostic
warning[W0004]: Redundant type test: C is always LocalI
  --> <input>:8:46
   |
 8 | assert(li.ping() == 7 and c.code() == 30 and c is LocalI)
   |                                              ^^^^^^^^^^^ always true
```

## Java interface implementation, imported Java package, and nested Java Map.Entry resolution

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: virtual modules
# skip wasm: not portable: Java package import: java.util
def jutil = import("java.util")
def Entry = java.util.Map.Entry
def Runner = class (def n: int) implements java.lang.Runnable (
    var ran = ""
    def run = fn mut () -> ( this.ran = "run:m" + this.n )
)
def runner = Runner(3)
assert(runner is java.lang.Runnable)
def r: mut shared java.lang.Runnable = runner
r.run()
assert(runner.ran == "run:m3")
```

```diagnostic
warning[W0004]: Redundant type test: Runner is always java.lang.Runnable
  --> <input>:8:8
   |
 8 | assert(runner is java.lang.Runnable)
   |        ^^^^^^^^^^^^^^^^^^^^^^^^^^^^ always true
```

## Babble interface extending a Java interface and calling a Java default via Supers

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: unsupported: Java interfaces
# skip wasm: not portable: java.util.function.IntPredicate
def SubI = interface extends java.util.function.IntPredicate (
    def test = fn (x: int): bool -> ( x > 0 )
    def alt = fn mut shared io (x: int): bool -> ( super(java.util.function.IntPredicate).negate().test(x) )
)
def SubC = class () implements SubI
def sub = SubC()
assert(sub is SubI and sub is java.util.function.IntPredicate)
assert(sub.test(5) and not sub.alt(5))
```

```diagnostic
warning[W0004]: Redundant type test: SubC is always SubI
  --> <input>:7:8
   |
 7 | assert(sub is SubI and sub is java.util.function.IntPredicate)
   |        ^^^^^^^^^^^ always true

warning[W0004]: Redundant type test: SubC is always java.util.function.IntPredicate
  --> <input>:7:24
   |
 7 | assert(sub is SubI and sub is java.util.function.IntPredicate)
   |                        ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^ always true
```

## Inherited interface default lookup across two levels (BabbleInterface.findDefault)

```babble
def G0 = interface ( def deep = fn (): string -> ( "deep" ) )
def G1 = interface extends G0 ()
def G2 = interface extends G1 ()
def GC = class () implements G2
assert(GC().deep() == "deep")
```

## Parameter modifier syntax errors in function literals (split fnParameters)

```babble
# skip interpreter-lean: expects a front-end error
def f = (def x: int) -> ( x )
```

```diagnostic
error[E0010]: Syntax error: unexpected '->'
  --> <input>:1:22
   |
 1 | def f = (def x: int) -> ( x )
   |                      ^^ expected end of input, ';', or newline
```

## Error: Syntax error: unexpected 'x'

```babble
# skip interpreter-lean: expects a front-end error
def f = (private x: int) -> ( x )
```

```diagnostic
error[E0010]: Syntax error: unexpected 'x'
  --> <input>:1:18
   |
 1 | def f = (private x: int) -> ( x )
   |                  ^ unexpected 'x'
```

## Error: Name already defined: x

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def C = class (x: int, x: int)
```

<!-- # QUESTIONABLE: Diagnostic span omits column number (line-only) and highlights the entire line -->

```diagnostic
error[E0102]: Name already defined: x
  --> <input>:1
   |
 1 | def C = class (x: int, x: int)
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: private only applies to members

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def C = class (private x: int)
```

<!-- # QUESTIONABLE: Diagnostic span omits column number (line-only) and highlights the entire line -->

```diagnostic
error[E0201]: private only applies to members
  --> <input>:1
   |
 1 | def C = class (private x: int)
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Case 10

```babble
# skip babblebabble: reports a different diagnostic
def V = record (def x: int)
assert(V(3).x == 3)
```

<!-- # QUESTIONABLE: Diagnostic span omits column number (line-only) and highlights the entire line -->

```diagnostic
warning[W0001]: def is redundant on a value class parameter: x
  --> <input>:1
   |
 1 | def V = record (def x: int)
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: equals is generated for value classes

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def V = record (def x: int) (
    def equals = fn (): bool -> ( true )
)
```

<!-- # QUESTIONABLE: Diagnostic span omits column number (line-only) and highlights the entire line -->

```diagnostic
error[E0230]: equals is generated for value classes
  --> <input>:2
   |
 2 |     def equals = fn (): bool -> ( true )
   |     ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: hashCode is generated for value classes

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def V = record (def x: int) (
    def hashCode = fn (): int -> ( 1 )
)
```

<!-- # QUESTIONABLE: Diagnostic span omits column number (line-only) and highlights the entire line -->

```diagnostic
error[E0230]: hashCode is generated for value classes
  --> <input>:2
   |
 2 |     def hashCode = fn (): int -> ( 1 )
   |     ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Case 13

```babble
# skip babblebabble: reports a different diagnostic
def C = class (def x: int) (
    def equals = fn (): bool -> ( true )
)
assert(C(1).equals())
```

<!-- # QUESTIONABLE: Diagnostic span omits column number (line-only) and highlights the entire line -->

```diagnostic
warning[W0001]: equals has no effect on ==: use a value class
  --> <input>:2
   |
 2 |     def equals = fn (): bool -> ( true )
   |     ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: An interface can only declare members

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def I = interface (
    def x: fn (): int
    println(1)
)
```

<!-- # QUESTIONABLE: Diagnostic span omits column number (line-only) and highlights the entire line -->

```diagnostic
error[E0201]: An interface can only declare members
  --> <input>:3
   |
 3 |     println(1)
   |     ^^^^^^^^^^
```

## Error: An interface can only declare members (2)

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: expects a front-end error
def I = interface (
    axiom java.lang.Math.abs: fn pure
)
```

<!-- # QUESTIONABLE: Diagnostic span omits column number (line-only) and highlights the entire line -->

```diagnostic
error[E0201]: An interface can only declare members
  --> <input>:2
   |
 2 |     axiom java.lang.Math.abs: fn pure
   |     ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: Interface members cannot be private: x

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def I = interface (
    private def x: fn (): int
)
```

<!-- # QUESTIONABLE: Diagnostic span omits column number (line-only) and highlights the entire line -->

```diagnostic
error[E0201]: Interface members cannot be private: x
  --> <input>:2
   |
 2 |     private def x: fn (): int
   |     ^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: An interface default must be a function literal: x

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def I = interface (
    def x = 1
)
```

<!-- # QUESTIONABLE: Diagnostic span omits column number (line-only) and highlights the entire line -->

```diagnostic
error[E0201]: An interface default must be a function literal: x
  --> <input>:2
   |
 2 |     def x = 1
   |     ^^^^^^^^^
```

## Error: private only applies to members (2)

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def f = fn () -> (
    private def x = 1
    x
)
```

<!-- # QUESTIONABLE: Diagnostic span omits column number (line-only) and highlights the entire line -->

```diagnostic
error[E0201]: private only applies to members
  --> <input>:2
   |
 2 |     private def x = 1
   |     ^^^^^^^^^^^^^^^^^
```

## Error: Name already defined: T

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def f of (T, T) = fn (x: T): T -> ( x )
```

```diagnostic
error[E0102]: Name already defined: T
  --> <input>:1:14
   |
 1 | def f of (T, T) = fn (x: T): T -> ( x )
   |              ^
```

## Error: Type parameters only apply to functions, classes, interfaces, and typ...

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def x of T = 1
```

```diagnostic
error[E0207]: Type parameters only apply to functions, classes, interfaces, and type aliases: x
  --> <input>:1:10
   |
 1 | def x of T = 1
   |          ^
```

## Error: export only applies to the top-level definitions of a file: x

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def f = fn () -> (
    export def x = 1
)
```

```diagnostic
error[E0111]: export only applies to the top-level definitions of a file: x
  --> <input>:2:5
   |
 2 |     export def x = 1
   |     ^^^^^^
```

## Error: Definition in a while test: x

```babble
# skip interpreter-lean: expects a front-end error
while def x = 1 do ( )
```

```diagnostic
error[E0107]: Definition in a while test: x
  --> <input>:1:11
   |
 1 | while def x = 1 do ( )
   |           ^
```

## Error: return in a parameter default

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def f = fn (x: int = ( return 1 )): int -> ( x )
```

```diagnostic
error[E0104]: return in a parameter default
  --> <input>:1:24
   |
 1 | def f = fn (x: int = ( return 1 )): int -> ( x )
   |                        ^^^^^^^^
```

## Error: return in a class body

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def C = class () (
    def x = ( return 1 )
)
```

```diagnostic
error[E0104]: return in a class body
  --> <input>:2:15
   |
 2 |     def x = ( return 1 )
   |               ^^^^^^^^
```

## Error: this cannot escape a value class under construction

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def V = record (x: int) (
    def self = this
)
```

<!-- # QUESTIONABLE: Diagnostic span omits column number (line-only) and highlights the entire line -->

```diagnostic
error[E0106]: this cannot escape a value class under construction
  --> <input>:2
   |
 2 |     def self = this
   |     ^^^^^^^^^^^^^^^
```

## Error: super must be called directly

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def I = interface ( def m = fn (): int -> ( 1 ) )
def C = class () implements I (
    def m = fn (): int -> (
        def s = super
        1
    )
)
```

```diagnostic
error[E0106]: super must be called directly
  --> <input>:4:17
   |
 4 |         def s = super
   |                 ^^^^^
```

## Error: super outside of a method

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def I = interface ( def m = fn (): int -> ( 1 ) )
def f = fn (): int -> ( super(I).m() )
```

```diagnostic
error[E0106]: super outside of a method
  --> <input>:2:25
   |
 2 | def f = fn (): int -> ( super(I).m() )
   |                         ^^^^^^^^
```

## Error: super outside of a method (2)

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def I = interface ( def m = fn (): int -> ( 1 ) )
def C = class () static (
    def f = fn (): int -> ( super(I).m() )
)
```

```diagnostic
error[E0106]: super outside of a method
  --> <input>:3:29
   |
 3 |     def f = fn (): int -> ( super(I).m() )
   |                             ^^^^^^^^
```

## Error: Member already defined: a

```babble
# skip interpreter-lean: expects a front-end error
def C = class () (
    def a = 1
    def a = 2
)
```

```diagnostic
error[E0102]: Member already defined: a
  --> <input>:3:9
   |
 2 |     def a = 1
   |     --------- previous definition of 'a' here
 3 |     def a = 2
   |         ^
```

## TypeChecks inheritance & interface validation errors

```babble
# skip babblebabble: expects an error outside the portable checker's scope
# skip interpreter-lean: expects a front-end error
def I = interface extends java.lang.String ()
```

<!-- # QUESTIONABLE: Diagnostic span omits column number (line-only) and highlights the entire line -->

```diagnostic
error[E0233]: Babble interfaces can only extend Java interfaces
  --> <input>:1
   |
 1 | def I = interface extends java.lang.String ()
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: Babble classes can only implement Java interfaces

```babble
# skip babblebabble: expects an error outside the portable checker's scope
# skip interpreter-lean: expects a front-end error
def C = class () implements java.lang.String
```

<!-- # QUESTIONABLE: Diagnostic span omits column number (line-only) and highlights the entire line -->

```diagnostic
error[E0233]: Babble classes can only implement Java interfaces
  --> <input>:1
   |
 1 | def C = class () implements java.lang.String
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: implements needs a statically known interface

```babble
# skip interpreter-lean: expects a front-end error
def C = class () implements int
```

```diagnostic
error[E0122]: Cannot implement closed built-in type: int
  --> <input>:1:29
   |
 1 | def C = class () implements int
   |                             ^^^
```

## Error: implements needs a statically known interface (2)

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def NotI = class ()
def C = class () implements NotI
```

<!-- # QUESTIONABLE: Diagnostic span omits column number (line-only) and highlights the entire line -->

```diagnostic
error[E0122]: implements needs a statically known interface
  --> <input>:2
   |
 2 | def C = class () implements NotI
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: Interface extends itself: I

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def I = interface extends I ()
```

<!-- # QUESTIONABLE: Diagnostic span omits column number (line-only) and highlights the entire line -->

```diagnostic
error[E0120]: Interface extends itself: I
  --> <input>:1
   |
 1 | def I = interface extends I ()
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: Conflicting defaults for m: I1, I2

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def I1 = interface ( def m = fn (): int -> ( 1 ) )
def I2 = interface ( def m = fn (): int -> ( 2 ) )
def C = class () implements I1, I2
```

<!-- # QUESTIONABLE: Diagnostic span omits column number (line-only) and highlights the entire line -->

```diagnostic
error[E0201]: Conflicting defaults for m: I1, I2
  --> <input>:3
   |
 3 | def C = class () implements I1, I2
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: m is private but I1 provides a public m

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def I1 = interface ( def m = fn (): int -> ( 1 ) )
def C = class () implements I1 (
    private def m = fn (): int -> ( 3 )
)
```

<!-- # QUESTIONABLE: Diagnostic span omits column number (line-only) and highlights the entire line -->

```diagnostic
error[E0211]: m is private but I1 provides a public m
  --> <input>:3
   |
 3 |     private def m = fn (): int -> ( 3 )
   |     ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: C.m is private and cannot implement Req.m

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def Req = interface ( def m: fn (): int )
def C = class () implements Req (
    private def m = fn (): int -> ( 3 )
)
```

```diagnostic
error[E0121]: C.m is private and cannot implement Req.m
  --> <input>:3:5
   |
 3 |     private def m = fn (): int -> ( 3 )
   |     ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: C.run takes 1 arguments, but Runnable.run() passes 0

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: expects a front-end error
def C = class () implements java.lang.Runnable (
    def run = fn (x: int) -> ( )
)
```

<!-- # QUESTIONABLE: Diagnostic span omits column number (line-only) and highlights the entire line -->

```diagnostic
error[E0220]: C.run takes 1 arguments, but Runnable.run() passes 0
  --> <input>:2
   |
 2 |     def run = fn (x: int) -> ( )
   |     ^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: I.run takes 1 arguments, but Runnable.run() passes 0

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: expects a front-end error
def I = interface extends java.lang.Runnable (
    def run = fn (x: int) -> ( )
)
```

<!-- # QUESTIONABLE: Diagnostic span omits column number (line-only) and highlights the entire line -->

```diagnostic
error[E0220]: I.run takes 1 arguments, but Runnable.run() passes 0
  --> <input>:2
   |
 2 |     def run = fn (x: int) -> ( )
   |     ^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: I2 is not implemented directly by C

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def I1 = interface ( def m = fn (): int -> ( 1 ) )
def I2 = interface ( def m = fn (): int -> ( 2 ) )
def C = class () implements I1 (
    def m = fn (): int -> ( super(I2).m() )
)
```

```diagnostic
error[E0230]: I2 is not implemented directly by C
  --> <input>:4:29
   |
 4 |     def m = fn (): int -> ( super(I2).m() )
   |                             ^^^^^^^^^
```

## Error: missing is not a member of I

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def I = interface (
    def req: fn (): int
    def callMissing = fn (): int -> ( this.missing() )
)
```

```diagnostic
error[E0210]: missing is not a member of I
  --> <input>:3:39
   |
 3 |     def callMissing = fn (): int -> ( this.missing() )
   |                                       ^^^^^^^^^^^^
```

## Error: Value members are read-only: x

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def V = record (x: int) (
    def bump = fn () -> ( this.x = 2 )
)
```

```diagnostic
error[E0213]: Value members are read-only: x
  --> <input>:2:27
   |
 2 |     def bump = fn () -> ( this.x = 2 )
   |                           ^^^^^^^^^^
```

## Error: Value members are read-only: x (2)

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a compile-time diagnostic
def V = record (x: int)
def v = V(1)
v.x = 2
```

```diagnostic
error[E0213]: Value members are read-only: x
  --> <input>:3:1
   |
 3 | v.x = 2
   | ^^^^^^^
```

## Private member and method-assignment checks on BabbleInstance / BabbleType + Member used before definition

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a compile-time diagnostic
# skip verifier-lean: outside the fragment: default arguments
def C = class (private def s: int = 1, def v: int = 2) (
    def m = fn (): int -> ( this.v )
) static (
    private def ps = 9
    def sm = fn (): int -> ( 1 )
)
C().s
```

```diagnostic
error[E0211]: s is private
  --> <input>:7:1
   |
 7 | C().s
   | ^^^^^
```

## Error: s is private

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a compile-time diagnostic
# skip verifier-lean: outside the fragment: default arguments
def C = class (private def s: int = 1, def v: int = 2)
C().s = 5
```

```diagnostic
error[E0211]: s is private
  --> <input>:2:1
   |
 2 | C().s = 5
   | ^^^^^^^^^
```

## Error: Cannot assign method: m

```babble
# skip interpreter-lean: expects a compile-time diagnostic
# skip verifier-lean: outside the fragment: default arguments
def C = class (def v: int = 2) (
    def m = fn (): int -> ( 1 )
)
def c = C()
c.m = c.m
```

```diagnostic
error[E0103]: Cannot assign method: m
  --> <input>:5:1
   |
 5 | c.m = c.m
   | ^^^^^^^^^
```

## Error: ps is private

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a compile-time diagnostic
def C = class () static (
    private def ps = 9
)
C.ps = 1
```

```diagnostic
error[E0211]: ps is private
  --> <input>:4:1
   |
 4 | C.ps = 1
   | ^^^^^^^^
```

## Error: Cannot assign method: sm

```babble
# skip interpreter-lean: expects a compile-time diagnostic
def C = class () static (
    def sm = fn (): int -> ( 1 )
)
C.sm = fn (): int -> ( 2 )
```

```diagnostic
error[E0103]: Cannot assign method: sm
  --> <input>:4:1
   |
 4 | C.sm = fn (): int -> ( 2 )
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: Member used before definition: late

```babble
def C = class () static (
    def a = this.late
    def late = 5
)
```

```error
Member used before definition: late
```

## Non-literal function-reference interface default is rejected

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def addOne = fn (x: int): int -> ( x + 1 )
def INonLit = interface ( def f: fn (x: int): int = addOne )
```

<!-- # QUESTIONABLE: Diagnostic span omits column number (line-only) and highlights the entire line -->

```diagnostic
error[E0201]: An interface default must be a function literal: f
  --> <input>:2
   |
 2 | def INonLit = interface ( def f: fn (x: int): int = addOne )
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Re-abstracted interface default without sibling provider still requires implementation

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def Root = interface (def val: fn (): int = fn (): int -> (42))
def ReAbstracted = interface extends Root (def val: fn (): int)
def Bad = class () implements ReAbstracted
```

```diagnostic
error[E0121]: Bad does not implement ReAbstracted.val
  --> <input>:3:11
   |
 3 | def Bad = class () implements ReAbstracted
   |           ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Prelude Babble interface Closer can be implemented without explicit import

```babble
# skip interpreter-lean: prelude std/atoms Closer interface
def Res = class (var closed: bool = false) implements Closer (
    def close = fn mut io (): void -> (this.closed = true)
)
def r = Res()
r.close()
assert(r.closed)
```
