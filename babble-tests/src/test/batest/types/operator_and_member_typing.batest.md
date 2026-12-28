# Operator and member typing: unary negation, integer literal ranges, binary operators

and operator methods on classes/unions/Java `Number`, compound assignment, safe selector `?.`,
and member/static assignment checks.
References: BIP002 (operator methods), BIP008 (static typing), BIP011 (core types), TypeChecker

```babble
# babble preamble
def Vec = class (var x: int) (
    def plus = fn (o: Vec): Vec -> ( Vec(this.x + o.x) )
    def minus = fn (o: Vec): Vec -> ( Vec(this.x - o.x) )
    def times = fn (k: int): Vec -> ( Vec(this.x * k) )
    def div = fn (k: int): Vec -> ( Vec(this.x + k) )
    def neg = fn (): Vec -> ( Vec(-(this.x)) )
)
def Box = class (var v: int) (
    def get = fn (): int -> ( this.v )
)
```

## Case 1

```babble
# skip interpreter-lean: unsupported: 'is'
def minI = -2147483648
assert(minI == -2147483648)
def u1: int | double = 5
def u2: int | double = 2.5
assert(-u1 == -5 and -u2 == -2.5)
def u3: int | double | Vec = Vec(3)
def r = -u3
assert(r is Vec and r.x == -3)
```

## Error: Integer out of range: -2147483649

```babble
# skip interpreter-lean: expects a front-end error
-2147483649
```

```diagnostic
error[E0238]: Integer out of range: -2147483649
  --> <input>:11:1
   |
11 | -2147483649
   | ^^^^^^^^^^^
   |
   = help: append 'L' for a 64-bit long literal: -2147483649L
```

## Error: Integer out of range: 9999999999

```babble
# skip interpreter-lean: expects a front-end error
9999999999
```

```diagnostic
error[E0238]: Integer out of range: 9999999999
  --> <input>:11:1
   |
11 | 9999999999
   | ^^^^^^^^^^
   |
   = help: append 'L' for a 64-bit long literal: 9999999999L
```

## Error: Integer out of range: -9999999999999

```babble
# skip interpreter-lean: expects a front-end error
-9999999999999
```

```diagnostic
error[E0238]: Integer out of range: -9999999999999
  --> <input>:11:1
   |
11 | -9999999999999
   | ^^^^^^^^^^^^^^
   |
   = help: append 'L' for a 64-bit long literal: -9999999999999L
```

## Error: Not a number: bad

```babble
# skip interpreter-lean: expects a front-end error
def bad: int? = 1
-bad
```

```diagnostic
error[E0208]: Not a number: bad
  --> <input>:12:2
   |
12 | -bad
   |  ^^^
```

## Error: Not a number: bad (2)

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def bad: int | string = 1
-bad
```

```diagnostic
error[E0208]: Not a number: bad
  --> <input>:12:2
   |
12 | -bad
   |  ^^^
```

## Case 7

```babble
def v1 = Vec(3)
def v2 = Vec(2)
def u: Vec | Vec = Vec(4)
assert((v1 + v2).x == 5 and (v1 - v2).x == 1)
assert((v1 * 3).x == 9 and (v1 / 1).x == 4 and (-v1).x == -3)
assert((u + Vec(5)).x == 9 and (-u).x == -4)
```

## Case 8

```babble
# skip verifier-lean: Featherweight stuck on an operator on operands outside its types
def Box2 = class (var x: int) (
    def plus = fn (o: Vec): Vec -> ( Vec(this.x + o.x + 10) )
)
def pick = fn (flag: bool): Vec | Box2 -> ( if flag then ( Vec(3) ) else ( Box2(1) ) )
assert((pick(false) + Vec(2)).x == 13)
assert((pick(true) + Vec(2)).x == 5)
```

## Case 9

```babble
def WidenOp = class () (
    def plus = fn (n) -> ( n + 1 )
)
def w = WidenOp()
assert(w + 1 == 2.0 and w + 2.5 == 3.5)
```

## Case 10

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: stuck: No such name: java
# skip wasm: not portable: java.lang.Integer.valueOf
def i1 = java.lang.Integer.valueOf(3)
def i2 = java.lang.Integer.valueOf(5)
assert(i1 < i2)
assert(i1 + i2 == 8)
def oneAny: any = 1
assert(not (oneAny == true))
```

## Error: Bad().plus is not callable

```babble
# skip interpreter-lean: expects a front-end error
def Bad = class () ( def plus = 42 )
Bad() + 1
```

```diagnostic
error[E0214]: Bad().plus is not callable
  --> <input>:12:1
   |
12 | Bad() + 1
   | ^^^^^^^^^
```

## Error: Too many parameters: 0 declared, 1 given

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def Bad = class () ( def plus = fn (): int -> ( 1 ) )
Bad() + 1
```

```diagnostic
error[E0220]: Too many parameters: 0 declared, 1 given
  --> <input>:12:1
   |
12 | Bad() + 1
   | ^^^^^^^^^
```

## Error: Missing parameter: b

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def Bad = class () ( def plus = fn (a: int, b: int): int -> ( a + b ) )
Bad() + 1
```

```diagnostic
error[E0220]: Missing parameter: b
  --> <input>:12:1
   |
12 | Bad() + 1
   | ^^^^^^^^^
```

## Error: Not a number: "a"

```babble
# skip interpreter-lean: expects a front-end error
def bad = "a" - 1
```

```diagnostic
error[E0208]: Not a number: "a"
  --> <input>:11:11
   |
11 | def bad = "a" - 1
   |           ^^^
```

## Error: Not comparable: 1 and "a"

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def bad = 1 < "a"
```

```diagnostic
error[E0232]: Not comparable: 1 and "a"
  --> <input>:11:11
   |
11 | def bad = 1 < "a"
   |           ^^^^^^^
```

## Error: Not comparable: A() and B()

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def A = class ()
def B = class ()
A() < B()
```

```diagnostic
error[E0232]: Not comparable: A() and B()
  --> <input>:13:1
   |
13 | A() < B()
   | ^^^^^^^^^
```

## Error: Not comparable: f1 and f2

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def f1 = fn () -> ( 1 )
def f2 = fn () -> ( 2 )
f1 < f2
```

```diagnostic
error[E0232]: Not comparable: f1 and f2
  --> <input>:13:1
   |
13 | f1 < f2
   | ^^^^^^^
```

## Case 18

```babble
var s = "hi"
s += "!"
def addParam = fn (var p: int): int -> ( p += 4; p )
def Counter = class (var x: int) (
    def bump = fn mut (d: int): int -> (
        this.x = 5
        this.x += d
        this.x
    )
)
assert(s == "hi!" and addParam(6) == 10 and Counter(1).bump(2) == 7)
```

## Case 19

```babble
def Comp = class (var i: int, var d: double, var s: string, var u: int | double) (
    def run = fn mut () -> (
        this.i += 2; this.i -= 1; this.d /= 2; this.s += "!"; this.u += 1.5
    )
)
def c = Comp(5, 9.0, "hi", 2)
c.i += 3; c.u /= 2
assert(c.i == 8 and c.u == 1.0)
c.run()
assert(c.i == 9 and c.d == 4.5 and c.s == "hi!" and c.u == 2.5)
```

## Error: Not a number: b

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
var b = true
b += false
```

```diagnostic
error[E0208]: Not a number: b
  --> <input>:12:1
   |
12 | b += false
   | ^^^^^^^^^^

error[E0208]: Not a number: false
  --> <input>:12:6
   |
12 | b += false
   |      ^^^^^
```

## Error: Not a number: s

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
var s = "hi"
s -= "i"
```

```diagnostic
error[E0208]: Not a number: s
  --> <input>:12:1
   |
12 | s -= "i"
   | ^^^^^^^^

error[E0208]: Not a number: "i"
  --> <input>:12:6
   |
12 | s -= "i"
   |      ^^^
```

## Error: Cannot assign to field .x through const shared reference

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a compile-time diagnostic
def Val = record (x: int)
var v = Val(1)
v.x += 1
```

```diagnostic
error[E0213]: Value members are read-only: x
  --> <input>:13:1
   |
13 | v.x += 1
   | ^^^^^^^^
```

## Case 23

```babble
# skip interpreter-lean: stuck: Not a function: null
def readSafe = fn (b: Box?): int? -> ( b?.v )
def callSafe = fn (b: Box?): int? -> ( b?.get() )
def nilBox: Box? = null
assert(readSafe(null) == null and readSafe(Box(4)) == 4)
assert(callSafe(null) == null and callSafe(Box(5)) == 5)
assert(nilBox?.v == null)
```

## Error: Not nullable: x

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
var x = 5
x?.foo
```

```diagnostic
error[E0212]: Not nullable: x
  --> <input>:12:1
   |
12 | x?.foo
   | ^^^^^^
```

## Error: Not a scope: opt

```babble
# skip interpreter-lean: expects a front-end error
def opt: Box? = Box(1)
opt.v
```

```diagnostic
error[E0212]: Not a scope: opt
  --> <input>:12:1
   |
12 | opt.v
   | ^^^^^
```

## Case 26

```babble
def GBox of T = class (var v: T) static (
    private var count = 0
    def setCount = fn io (n: int) -> ( this.count = n )
    def getCount = fn volatile (): int -> ( this.count )
)
def b = GBox(10)
b.v = 20
GBox.setCount(5)
assert(b.v == 20 and GBox.getCount() == 5)
```

## Error: Not a scope: (5)

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
(5).x = 1
```

```diagnostic
error[E0212]: Not a scope: (5)
  --> <input>:11:1
   |
11 | (5).x = 1
   | ^^^^^^^^^
```

## Error: Not a scope: 42

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
42.x = 1
```

```diagnostic
error[E0212]: Not a scope: 42
  --> <input>:11:1
   |
11 | 42.x = 1
   | ^^^^^^^^
```

## Error: No such member: missing

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a compile-time diagnostic
def c = Box(1)
c.missing = 1
```

```diagnostic
error[E0210]: No such member: missing
  --> <input>:12:1
   |
12 | c.missing = 1
   | ^^^^^^^^^^^^^
```

## Error: No such member: missing (2)

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a compile-time diagnostic
def C = class () static ( def s = 1 )
C.missing = 1
```

```diagnostic
error[E0210]: No such member: missing
  --> <input>:12:1
   |
12 | C.missing = 1
   | ^^^^^^^^^^^^^
```

## Error: x is private

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a compile-time diagnostic
def C = class () ( private var x: int = 1 )
def c = C()
c.x = 2
```

```diagnostic
error[E0211]: x is private
  --> <input>:13:1
   |
13 | c.x = 2
   | ^^^^^^^
```

## Error: p is private

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a compile-time diagnostic
def Priv = class (private def p: int)
def b = Priv(1)
b.p = 2
```

```diagnostic
error[E0211]: p is private
  --> <input>:13:1
   |
13 | b.p = 2
   | ^^^^^^^
```

## Error: No such field in array of char: length (use size())

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: expects a front-end error
def arr = java.lang.String("abc").toCharArray()
arr.length = 5
```

```diagnostic
error[E0232]: No such field in array of char: length (use size())
  --> <input>:12:1
   |
12 | arr.length = 5
   | ^^^^^^^^^^^^^^
```

## Assigning to a field of a const shared value is rejected

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def Cell = class (var v: int)
def fb: shared Cell = freeze(Cell(1))
fb.v = 2
```

```diagnostic
error[E0313]: Cannot assign to field .v through const shared reference
  --> <input>:13:1
   |
13 | fb.v = 2
   | ^^^^^^^^
```

## Reading and writing fields through a bounded TypeVar and a generic instance

```babble
def GCell of T = class (var v: T)
def setCell of (T: GCell of int) = fn (b: mut T, x: int) -> ( b.v = x )
def b = GCell of int (1)
setCell(b, 9)
assert(b.v == 9)
```

## Selecting a member on an unbounded TypeVar is rejected

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def bad of T = fn (x: T) -> ( x.foo )
```

```diagnostic
error[E0212]: Not a scope: x
  --> <input>:11:31
   |
11 | def bad of T = fn (x: T) -> ( x.foo )
   |                               ^^^^^
```

## CoreCollection static member errors and sortedset/sortedmap/entry selection

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def bad = sortedset.missing
```

```diagnostic
error[E0201]: No such name in java.util.SortedSet: missing
  --> <input>:11:11
   |
11 | def bad = sortedset.missing
   |           ^^^^^^^^^^^^^^^^^
```

## Error: No such name in java.util.List: missing

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def bad = (list of int).missing
```

```diagnostic
error[E0201]: No such name in java.util.List: missing
  --> <input>:11:11
   |
11 | def bad = (list of int).missing
   |           ^^^^^^^^^^^^^^^^^^^^^
```

## Error: No such name in java.util.SortedMap: missing

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def bad = sortedmap.missing
```

```diagnostic
error[E0201]: No such name in java.util.SortedMap: missing
  --> <input>:11:11
   |
11 | def bad = sortedmap.missing
   |           ^^^^^^^^^^^^^^^^^
```

## Error: No such name in java.util.Map.Entry: missing

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def bad = entry.missing
```

```diagnostic
error[E0201]: No such name in java.util.Map.Entry: missing
  --> <input>:11:11
   |
11 | def bad = entry.missing
   |           ^^^^^^^^^^^^^
```

## Interface conformance: incompatible override return type is rejected

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def IFoo = interface ( def get: fn (): int )
def BadFoo = class () implements IFoo ( def get = fn (): string -> ( "no" ) )
```

```diagnostic
error[E0201]: Type error: expected (): int, got (): string
  --> <input>:12:41
   |
12 | def BadFoo = class () implements IFoo ( def get = fn (): string -> ( "no" ) )
   |                                         ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Inherited default method conformance mismatch against sibling required interface

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def IBase = interface ( def get = fn (): any -> ( 1 ) )
def IReq = interface ( def get: fn (): int )
def BadSub = class () implements IBase, IReq
```

```diagnostic
error[E0201]: Type error: expected (): int, got (): any
  --> <input>:13:14
   |
13 | def BadSub = class () implements IBase, IReq
   |              ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Inherited member lookup across multi-level interface hierarchy and Java field selection

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: stuck: No such name: java
# skip wasm: not portable: java.awt.Point
def IA = interface ( def a = fn (): int -> ( 1 ) )
def IB = interface extends IA ( def b = fn (): int -> ( 2 ) )
def Impl = class () implements IB
def p = java.awt.Point(3, 4)
assert(Impl().a() + Impl().b() + p.x + p.y == 10)
```
