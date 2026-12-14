# Interfaces, inheritance, Java interface bridges, and scope/type validation errors

References: BIP002 (interfaces, classes, records, super), BIP005 (cross-module interfaces)
Targets: BlockScopes, TypeChecks, BabbleInterface, BabbleInstance, BabbleType, Supers

```babble
;; babble module=iface_mod.ba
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
;; skip babblebabble: expects front-end warnings
;; skip interpreter-lean: virtual modules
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

```stderr
Warning: Redundant type test: C is always MI
Warning: Redundant type test: C is always MI
```

## Local interface combined with a module-exported interface

```babble
;; skip babblebabble: expects front-end warnings
;; skip interpreter-lean: virtual modules
def m = import("iface_mod.ba")
def LocalI = interface ( def ping = fn (): int -> ( 7 ) )
def C = class (def n: int) implements m.PI, LocalI (
    def code = fn (): int -> ( this.n * 10 )
)
def c = C(3)
def li: LocalI = c
assert(li.ping() == 7 and c.code() == 30 and c is LocalI)
```

```stderr
Warning: Redundant type test: C is always LocalI
```

## Java interface implementation, imported Java package, and nested Java Map.Entry resolution

```babble
;; skip babblebabble: expects front-end warnings
;; skip interpreter-lean: virtual modules
;; skip wasm, native: not portable: Java package import: java.util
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

```stderr
Warning: Redundant type test: Runner is always java.lang.Runnable
```

## Babble interface extending a Java interface and calling a Java default via Supers

```babble
;; skip babblebabble: expects front-end warnings
;; skip interpreter-lean: unsupported: Java interfaces
;; skip wasm, native: not portable: java.util.function.IntPredicate
def SubI = interface extends java.util.function.IntPredicate (
    def test = fn (x: int): bool -> ( x > 0 )
    def alt = fn io mut shared (x: int): bool -> ( super(java.util.function.IntPredicate).negate().test(x) )
)
def SubC = class () implements SubI ()
def sub = SubC()
assert(sub is SubI and sub is java.util.function.IntPredicate)
assert(sub.test(5) and not sub.alt(5))
```

```stderr
Warning: Redundant type test: SubC is always SubI
Warning: Redundant type test: SubC is always java.util.function.IntPredicate
```

## Inherited interface default lookup across two levels (BabbleInterface.findDefault)

```babble
def G0 = interface ( def deep = fn (): string -> ( "deep" ) )
def G1 = interface extends G0 ()
def G2 = interface extends G1 ()
def GC = class () implements G2 ()
assert(GC().deep() == "deep")
```

## Parameter modifier syntax errors in function literals (split fnParameters)

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def f = (def x: int) -> ( x )
```

```error
Syntax error: unexpected '->'
```

## Error: Syntax error: unexpected 'x'

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def f = (private x: int) -> ( x )
```

```error
Syntax error: unexpected 'x'
```

## Error: Name already defined: x

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def C = class (x: int, x: int) ()
```

```error
Name already defined: x
```

## Error: private only applies to members

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def C = class (private x: int) ()
```

```error
private only applies to members
```

## Case 10

```babble
;; skip babblebabble: expects front-end warnings
def V = record (def x: int) ()
assert(V(3).x == 3)
```

```stderr
Warning: def is redundant on a value class parameter: x
```

## Error: equals is generated for value classes

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def V = record (def x: int) (
    def equals = fn (): bool -> ( true )
)
```

```error
equals is generated for value classes
```

## Error: hashCode is generated for value classes

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def V = record (def x: int) (
    def hashCode = fn (): int -> ( 1 )
)
```

```error
hashCode is generated for value classes
```

## Case 13

```babble
;; skip babblebabble: expects front-end warnings
def C = class (def x: int) (
    def equals = fn (): bool -> ( true )
)
assert(C(1).equals())
```

```stderr
Warning: equals has no effect on ==: use a value class
```

## Error: An interface can only declare members

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def I = interface (
    def x: fn (): int
    println(1)
)
```

```error
An interface can only declare members
```

## Error: An interface can only declare members (2)

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def I = interface (
    axiom java.lang.Math.abs: fn pure
)
```

```error
An interface can only declare members
```

## Error: Interface members cannot be private: x

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def I = interface (
    private def x: fn (): int
)
```

```error
Interface members cannot be private: x
```

## Error: An interface default must be a function literal: x

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def I = interface (
    def x = 1
)
```

```error
An interface default must be a function literal: x
```

## Error: private only applies to members (2)

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def f = fn () -> (
    private def x = 1
    x
)
```

```error
private only applies to members
```

## Error: Name already defined: T

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def f of (T, T) = fn (x: T): T -> ( x )
```

```error
Name already defined: T
```

## Error: Type parameters only apply to functions, classes, interfaces, and typ...

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def x of T = 1
```

```error
Type parameters only apply to functions, classes, interfaces, and type aliases: x
```

## Error: export only applies to the top-level definitions of a file: x

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def f = fn () -> (
    export def x = 1
)
```

```error
export only applies to the top-level definitions of a file: x
```

## Error: Definition in a while test: x

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
while def x = 1 then ( )
```

```error
Definition in a while test: x
```

## Error: return in a parameter default

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def f = fn (x: int = ( return 1 )): int -> ( x )
```

```error
return in a parameter default
```

## Error: return in a class body

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def C = class () (
    def x = ( return 1 )
)
```

```error
return in a class body
```

## Error: this cannot escape a value class under construction

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def V = record (x: int) (
    def self = this
)
```

```error
this cannot escape a value class under construction
```

## Error: super must be called directly

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def I = interface ( def m = fn (): int -> ( 1 ) )
def C = class () implements I (
    def m = fn (): int -> (
        def s = super
        1
    )
)
```

```error
super must be called directly
```

## Error: super outside of a method

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def I = interface ( def m = fn (): int -> ( 1 ) )
def f = fn (): int -> ( super(I).m() )
```

```error
super outside of a method
```

## Error: super outside of a method (2)

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def I = interface ( def m = fn (): int -> ( 1 ) )
def C = class () (
) static (
    def f = fn (): int -> ( super(I).m() )
)
```

```error
super outside of a method
```

## Error: Member already defined: a

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def C = class () (
    def a = 1
    def a = 2
)
```

```error
Member already defined: a
```

## TypeChecks inheritance & interface validation errors

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def I = interface extends java.lang.String ()
```

```error
Babble interfaces can only extend Java interfaces
```

## Error: Babble classes can only implement Java interfaces

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def C = class () implements java.lang.String ()
```

```error
Babble classes can only implement Java interfaces
```

## Error: implements needs a statically known interface

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def C = class () implements int ()
```

```error
implements needs a statically known interface
```

## Error: implements needs a statically known interface (2)

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def NotI = class () ()
def C = class () implements NotI ()
```

```error
implements needs a statically known interface
```

## Error: Interface extends itself: I

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def I = interface extends I ()
```

```error
Interface extends itself: I
```

## Error: Conflicting defaults for m: I1, I2

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def I1 = interface ( def m = fn (): int -> ( 1 ) )
def I2 = interface ( def m = fn (): int -> ( 2 ) )
def C = class () implements I1, I2 ()
```

```error
Conflicting defaults for m: I1, I2
```

## Error: m is private but I1 provides a public m

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def I1 = interface ( def m = fn (): int -> ( 1 ) )
def C = class () implements I1 (
    private def m = fn (): int -> ( 3 )
)
```

```error
m is private but I1 provides a public m
```

## Error: C.m is private and cannot implement Req.m

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def Req = interface ( def m: fn (): int )
def C = class () implements Req (
    private def m = fn (): int -> ( 3 )
)
```

```error
C.m is private and cannot implement Req.m
```

## Error: C.run takes 1 arguments, but Runnable.run() passes 0

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def C = class () implements java.lang.Runnable (
    def run = fn (x: int) -> ( )
)
```

```error
C.run takes 1 arguments, but Runnable.run() passes 0
```

## Error: I.run takes 1 arguments, but Runnable.run() passes 0

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def I = interface extends java.lang.Runnable (
    def run = fn (x: int) -> ( )
)
```

```error
I.run takes 1 arguments, but Runnable.run() passes 0
```

## Error: I2 is not implemented directly by C

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def I1 = interface ( def m = fn (): int -> ( 1 ) )
def I2 = interface ( def m = fn (): int -> ( 2 ) )
def C = class () implements I1 (
    def m = fn (): int -> ( super(I2).m() )
)
```

```error
I2 is not implemented directly by C
```

## Error: missing is not a member of I

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def I = interface (
    def req: fn (): int
    def callMissing = fn (): int -> ( this.missing() )
)
```

```error
missing is not a member of I
```

## Error: Value members are read-only: x

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def V = record (x: int) (
    def bump = fn () -> ( this.x = 2 )
)
```

```error
Value members are read-only: x
```

## Error: Value members are read-only: x (2)

```babble
;; skip babblebabble: expects a front-end error
def V = record (x: int) ()
def v = V(1)
v.x = 2
```

```error
Value members are read-only: x
```

## Private member and method-assignment checks on BabbleInstance / BabbleType + Member used before definition

```babble
;; skip babblebabble: expects a front-end error
;; skip verifier-lean: outside the fragment: default arguments
def C = class (private def s: int = 1, def v: int = 2) (
    def m = fn (): int -> ( this.v )
) static (
    private def ps = 9
    def sm = fn (): int -> ( 1 )
)
C().s
```

```error
s is private
```

## Error: s is private

```babble
;; skip babblebabble: expects a front-end error
;; skip verifier-lean: outside the fragment: default arguments
def C = class (private def s: int = 1, def v: int = 2) ()
C().s = 5
```

```error
s is private
```

## Error: Cannot assign method: m

```babble
;; skip babblebabble: expects a front-end error
;; skip verifier-lean: outside the fragment: default arguments
def C = class (def v: int = 2) (
    def m = fn (): int -> ( 1 )
)
def c = C()
c.m = c.m
```

```error
Cannot assign method: m
```

## Error: ps is private

```babble
;; skip babblebabble: expects a front-end error
def C = class () () static (
    private def ps = 9
)
C.ps = 1
```

```error
ps is private
```

## Error: Cannot assign method: sm

```babble
;; skip babblebabble: expects a front-end error
def C = class () () static (
    def sm = fn (): int -> ( 1 )
)
C.sm = fn (): int -> ( 2 )
```

```error
Cannot assign method: sm
```

## Error: Member used before definition: late

```babble
def C = class () () static (
    def a = this.late
    def late = 5
)
```

```error
Member used before definition: late
```

## Non-literal function-reference interface default is rejected

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def addOne = fn (x: int): int -> ( x + 1 )
def INonLit = interface ( def f: fn (x: int): int = addOne )
```

```error
An interface default must be a function literal: f
```

## Re-abstracted interface default without sibling provider still requires implementation

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def Root = interface (def val: fn (): int = fn (): int -> (42))
def ReAbstracted = interface extends Root (def val: fn (): int)
def Bad = class () implements ReAbstracted ()
```

```error
Bad does not implement ReAbstracted.val
```
