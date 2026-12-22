# Run-time member checks, record equality and printing, statics, and constructors

References: `BIP002` (classes, records, objects, static blocks), `BIP046-P3` (Babble Core and the Featherweight Babble translation run these cases against each other: each run-time member check below is a branch of the translated member dispatchers).

## Member used before its definition throws a catchable exception

```babble
def Bad = class () ( def a = this.b; def b = 1 )
def r = try ( Bad(); 0 ) catch ( 7 )
assert(r == 7)
```

## A method used before its definition throws like a field

```babble
def Early = class () (
    def first = fn (): int -> ( 1 )
    def a = this.first()
    def b = this.later()
    def later = fn (): int -> ( 2 )
)
Early()
```

```error
Member used before definition: later
```

## Writing a def member

```babble
# skip babblebabble: expects a front-end error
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

## A constructor writes its own members while it runs

```babble
def C = class (var x: int) ( def y = (this.x = 7; this.x + 1) )
def c = C(1)
assert(c.x == 7 and c.y == 8)
```

## An init block writes a member

```babble
def C = class (var x: int) ( init (this.x = this.x * 2) )
assert(C(21).x == 42)
```

## Assigning a method

```babble
# skip babblebabble: expects a front-end error
# skip interpreter-lean: expects a compile-time diagnostic
def C = class () ( def m = fn (): int -> ( 1 ) )
def c = C()
c.m = c.m
```

```diagnostic
error[E0103]: Cannot assign method: m
  --> <input>:3:1
   |
 3 | c.m = c.m
   | ^^^^^^^^^
```

## Writing a missing member

```babble
# skip babblebabble: expects a front-end error
# skip interpreter-lean: expects a compile-time diagnostic
def C = class ()
def c = C()
c.zz = 1
```

```diagnostic
error[E0210]: No such member: zz
  --> <input>:3:1
   |
 3 | c.zz = 1
   | ^^^^^^^^
```

## Records are equal by value, class instances by identity

```babble
def P = record (x: int, b: bool)
def K = class (def x: int)
def k = K(1)
def k2 = k
assert(P(1, true) == P(1, true) and P(1, true) != P(1, false))
assert(P(1, true) != P(2, true))
assert(k == k2 and k != K(1))
```

## Nested records compare and print field by field

```babble
def In = record (v: int)
def Out = record (a: In, f: bool)
def o = Out(In(3), false)
assert(o == Out(In(3), false) and o != Out(In(4), false))
println(o)
```

```stdout
Out(a: In(v: 3), f: false)
```

## Printing a class and an interface

```babble
def C = class ()
println(C)
def I = interface ( def m: fn (): int )
println(I)
```

```stdout
class C
interface I
```

## A static factory updates a private static counter

```babble
def C = class (def v: int) static (
    private var made = 0
    def make = fn io (v: int): C -> ( this.made += 1; this(v) )
    def count = fn io (): int -> ( this.made )
)
def a = C.make(5)
def b = C.make(6)
assert(a.v + b.v == 11 and C.count() == 2)
```

## Writing a static def member

```babble
# skip babblebabble: expects a front-end error
# skip interpreter-lean: expects a compile-time diagnostic
def C = class () static ( def k = 1 )
C.k = 2
```

```diagnostic
error[E0201]: Cannot assign to def member: k
  --> <input>:2:1
   |
 2 | C.k = 2
   | ^^^^^^^
```

## Static member used before its definition

```babble
def C = class () static ( def a = this.b; def b = 2 )
```

```error
Member used before definition: b
```

## A singleton object keeps its state

```babble
def counter = object ( var n = 0; def inc = fn mut (): int -> ( this.n += 1; this.n ) )
counter.inc()
counter.inc()
assert(counter.n == 2)
```

## Methods share their instance's constructor parameters and fields

```babble
def Acc = class (start: int) (
    var total = start
    def add = fn mut (x: int): int -> ( this.total += x; this.total )
)
def a = Acc(10)
def b = Acc(100)
a.add(1)
b.add(2)
assert(a.add(0) == 11 and b.add(0) == 102)
```

## The receiver of a compound assignment is evaluated once

```babble
def Box = class (var x: int)
var calls = 0
def b = Box(1)
def get = fn io (): mut shared Box -> ( calls += 1; b )
get().x += 5
get().x *= 2
assert(b.x == 12 and calls == 2)
```

## An exception in a constructor propagates after its effects

```babble
var leak = 0
def C = class (var x: int) ( init io ( leak = 1; throw exception("boom") ) )
def r = try ( C(1); 0 ) catch ( 2 )
assert(leak == 1 and r == 2)
```

## Operator methods on records

```babble
def V = record (x: int) (
    def plus = fn (o: V): V -> ( V(this.x + o.x) )
    def neg = fn (): V -> ( V(0 - this.x) )
)
def a = V(2)
assert((a + a) == V(4) and -a == V(-2))
println(a + V(3))
```

```stdout
V(x: 5)
```

## A missing operator method

```babble
# skip babblebabble: expects a front-end error
# skip interpreter-lean: expects a compile-time diagnostic
def E = class ()
print(E() + 1)
```

```diagnostic
error[E0210]: No such member: plus
  --> <input>:2:7
   |
 2 | print(E() + 1)
   |       ^^^^^^^
```

## A method recurses through this

```babble
def F = class () (
    def fact = fn (n: int): int -> ( if n <= 1 then ( 1 ) else ( n * this.fact(n - 1) ) )
)
assert(F().fact(10) == 3628800)
```
