# Immutable def and mutable var across all declaration sites

References: `BIP034-I1` (`BIP034-D1` through `BIP034-D11`), `BlockScopes`, `TypeChecks`, `ClassShape`, `Slot`, `Members`.

## Local and top-level var mutation and def immutability

```babble
def c = 10
var acc = c
acc += 5
assert(c == 10 and acc == 15)
```

## var accepted as memberName in selector and named argument (not a syntax error)

```babble
# skip interpreter-lean: expects a front-end error
"hi".var
```

```diagnostic
error[E0201]: No such name in java.lang.String: var
  --> <input>:1:1
   |
 1 | "hi".var
   | ^^^^^^^^
```

## var accepted as named argument label (not a syntax error)

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def f = fn (x: int): int -> ( x )
f(var: 1)
```

```diagnostic
error[E0220]: No such parameter: var
  --> <input>:2:1
   |
 2 | f(var: 1)
   | ^^^^^^^^^
```

## Mutable fn parameter (var) is local-only and matches fn (int) type

```babble
# skip interpreter-lean: unsupported: 'list'
def bump = fn (var n: int, k: int): int -> ( n += k; n )
def f: fn (int, int): int = bump
def g = fn (var xs: mut list of int): int -> ( xs.add(9); xs = list(1, 2); xs.size() )
def buf = list(0)
assert(bump(3, 4) == 7 and f(10, 5) == 15 and g(buf) == 2 and buf.size() == 2)
```

## var f = fn ... in class and object is a mutable field, not a method

```babble
def C = class () (
    var cb: fn (int): int = fn (x: int): int -> ( x + 1 )
    def run = fn (v: int): int -> ( this.cb(v) )
)
def inst = C()
assert(inst.run(4) == 5)
inst.cb = fn (x: int): int -> ( x * 10 )
assert(inst.run(4) == 40)
def o = (class () ( var f = fn (x: int): int -> ( x + 2 ) ))()
assert(o.f(3) == 5)
o.f = fn (x: int): int -> ( x * 3 )
assert(o.f(3) == 9)
```

## Class header def vs var fields and private var

```babble
# skip verifier-lean: outside the fragment: default arguments
def Box = class (def id: int, var count: int, private var hidden: int = 0) (
    def bump = fn mut (d: int): int -> ( this.count += d; this.hidden += d; this.hidden )
)
def b = Box(1, 10)
b.count = 20
assert(b.id == 1 and b.count == 20 and b.bump(5) == 5 and b.count == 25)
```

## Static def and private static var encapsulation

```babble
def C = class () static (
    def tag = "C"
    private var total = 0
    def add = fn io (n: int): int -> ( this.total += n; this.total )
    def get = fn volatile (): int -> ( this.total )
)
assert(C.tag == "C" and C.add(3) == 3 and C.get() == 3)
```

## Interface def requirement satisfied by both def and var class fields

```babble
def HasX = interface ( def x: int )
def ConstX = class (def x: int) implements HasX
def MutX = class (var x: int) implements HasX
def readX = fn (h: HasX): int -> ( h.x )
def m = MutX(3)
m.x = 9
assert(readX(ConstX(2)) == 2 and readX(m) == 9)
```

## Error: Cannot assign to def: x

```babble
# skip interpreter-lean: expects a front-end error
def x = 1
x = 2
```

```diagnostic
error[E0103]: Cannot assign to def: x
  --> <input>:2:1
   |
 2 | x = 2
   | ^
```

## Error: Cannot assign to parameter: x

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def f = fn (x: int): int -> ( x = 2; x )
f(1)
```

```diagnostic
error[E0220]: Cannot assign to parameter: x
  --> <input>:1:31
   |
 1 | def f = fn (x: int): int -> ( x = 2; x )
   |                               ^
```

## Error: Cannot assign to bare class parameter: x

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def C = class (x: int) ( def y = ( x = 2; x ) )
C(1)
```

```diagnostic
error[E0220]: Cannot assign to parameter: x
  --> <input>:1:36
   |
 1 | def C = class (x: int) ( def y = ( x = 2; x ) )
   |                                    ^
```

## Error: Cannot assign to def member on class

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a compile-time diagnostic
def C = class (def x: int)
def c = C(1)
c.x = 2
```

```diagnostic
error[E0201]: Cannot assign to def member: x
  --> <input>:3:1
   |
 3 | c.x = 2
   | ^^^^^^^
```

## Error: Cannot assign to def member via this inside class body

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a compile-time diagnostic
def C = class (def x: int) (
    def m = fn mut () -> ( this.x = 2 )
)
C(1).m()
```

```diagnostic
error[E0201]: Cannot assign to def member: x
  --> <input>:2:28
   |
 2 |     def m = fn mut () -> ( this.x = 2 )
   |                            ^^^^^^^^^^
```

## Error: Cannot assign to def member dynamically through any receiver

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def C = class (def x: int)
def dyn = fn (o: any) -> ( o )
def c = dyn(C(1))
(c as C).x = 2
```

```diagnostic
error[E0201]: Cannot assign to def member: x
  --> <input>:4:1
   |
 4 | (c as C).x = 2
   | ^^^^^^^^^^^^^^
```

## Error: Cannot assign to static def member

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a compile-time diagnostic
def C = class () static ( def s = 1 )
C.s = 2
```

```diagnostic
error[E0201]: Cannot assign to def member: s
  --> <input>:2:1
   |
 2 | C.s = 2
   | ^^^^^^^
```

## Error: Cannot assign to def member on object literal

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a compile-time diagnostic
def o = (class () ( def v = 1 ))()
o.v = 2
```

```diagnostic
error[E0201]: Cannot assign to def member: v
  --> <input>:2:1
   |
 2 | o.v = 2
   | ^^^^^^^
```

## Error: Declaration requires an initializer on def

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def x: int?
```

<!-- # QUESTIONABLE: Diagnostic span omits column number (line-only) and highlights the entire line -->

```diagnostic
error[E0201]: Declaration requires an initializer: x
  --> <input>:1
   |
 1 | def x: int?
   | ^^^^^^^^^^^
```

## Error: Declaration requires an initializer on var

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
var x: int?
```

<!-- # QUESTIONABLE: Diagnostic span omits column number (line-only) and highlights the entire line -->

```diagnostic
error[E0201]: Declaration requires an initializer: x
  --> <input>:1
   |
 1 | var x: int?
   | ^^^^^^^^^^^
```

## Error: Cannot export a var

```babble
# skip interpreter-lean: expects a front-end error
export var count = 0
```

```diagnostic
error[E0109]: Cannot export a var: count
  --> <input>:1:8
   |
 1 | export var count = 0
   |        ^^^
```

## Error: Value class members cannot be var (header)

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def P = record (var x: int)
```

<!-- # QUESTIONABLE: Diagnostic span omits column number (line-only) and highlights the entire line -->

```diagnostic
error[E0201]: Value class members cannot be var: x
  --> <input>:1
   |
 1 | def P = record (var x: int)
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: Value class members cannot be var (body)

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def P = record (x: int) ( var y = 1 )
```

<!-- # QUESTIONABLE: Diagnostic span omits column number (line-only) and highlights the entire line -->

```diagnostic
error[E0201]: Value class members cannot be var: y
  --> <input>:1
   |
 1 | def P = record (x: int) ( var y = 1 )
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: Interface members cannot be var

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def I = interface ( var x: int )
```

<!-- # QUESTIONABLE: Diagnostic span omits column number (line-only) and highlights the entire line -->

```diagnostic
error[E0201]: Interface members cannot be var: x
  --> <input>:1
   |
 1 | def I = interface ( var x: int )
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: Public static members cannot be var

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def C = class () static ( var s = 1 )
```

<!-- # QUESTIONABLE: Diagnostic span omits column number (line-only) and highlights the entire line -->

```diagnostic
error[E0201]: Public static members cannot be var: s
  --> <input>:1
   |
 1 | def C = class () static ( var s = 1 )
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: Type parameters only apply to def

```babble
# skip interpreter-lean: expects a front-end error
var id of T = fn (x: T): T -> ( x )
```

```diagnostic
error[E0010]: Syntax error: unexpected 'of'
  --> <input>:1:8
   |
 1 | var id of T = fn (x: T): T -> ( x )
   |        ^^ expected end of input, ';', or newline
```

## Error: Type alias must be declared with def

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
var Num = type int | double
```

```diagnostic
error[E0207]: Type alias must be declared with def: Num
  --> <input>:1:1
   |
 1 | var Num = type int | double
   | ^^^
```

## REPL session: earlier def cannot be reassigned, earlier var can

```babble
# babble session
# skip wasm, interpreter-babble-wasm-o2: session case (no Wasm REPL)
# skip interpreter-lean: session
def x = 1
var y = 10
```

```babble
# babble session
y = y + x
assert(y == 11)
```

```babble
# babble session
x = 2
```

```diagnostic
error[E0103]: Cannot assign to def: x
  --> <input>:1:1
   |
 1 | x = 2
   | ^
```
