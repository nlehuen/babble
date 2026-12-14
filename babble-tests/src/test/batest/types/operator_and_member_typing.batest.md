# Operator and member typing: unary negation, integer literal ranges, binary operators

and operator methods on classes/unions/Java `Number`, compound assignment, safe selector `?.`,
and member/static assignment checks.
References: BIP002 (operator methods), BIP008 (static typing), BIP011 (core types), TypeChecker

```babble
;; babble preamble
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
;; skip interpreter-lean: unsupported: 'is'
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
;; skip babblebabble, interpreter-lean: expects a front-end error
-2147483649
```

```error
Integer out of range: -2147483649
```

## Error: Integer out of range: 9999999999

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
9999999999
```

```error
Integer out of range: 9999999999
```

## Error: Integer out of range: -9999999999999

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
-9999999999999
```

```error
Integer out of range: -9999999999999
```

## Error: Not a number: bad

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def bad: int? = 1
-bad
```

```error
Not a number: bad
```

## Error: Not a number: bad (2)

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def bad: int | string = 1
-bad
```

```error
Not a number: bad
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
;; skip verifier-lean: Featherweight stuck on an operator on operands outside its types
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
;; skip babblebabble: uses Java classes
;; skip interpreter-lean: stuck: No such name: java
;; skip wasm, native: not portable: java.lang.Integer.valueOf
def i1 = java.lang.Integer.valueOf(3)
def i2 = java.lang.Integer.valueOf(5)
assert(i1 < i2)
assert(i1 + i2 == 8)
def oneAny: any = 1
assert(not (oneAny == true))
```

## Error: Bad().plus is not callable

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def Bad = class () ( def plus = 42 )
Bad() + 1
```

```error
Bad().plus is not callable
```

## Error: Too many parameters: 0 declared, 1 given

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def Bad = class () ( def plus = fn (): int -> ( 1 ) )
Bad() + 1
```

```error
Too many parameters: 0 declared, 1 given
```

## Error: Missing parameter: b

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def Bad = class () ( def plus = fn (a: int, b: int): int -> ( a + b ) )
Bad() + 1
```

```error
Missing parameter: b
```

## Error: Not a number: "a"

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def bad = "a" - 1
```

```error
Not a number: "a"
```

## Error: Not comparable: 1 and "a"

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def bad = 1 < "a"
```

```error
Not comparable: 1 and "a"
```

## Error: Not comparable: A() and B()

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def A = class () ()
def B = class () ()
A() < B()
```

```error
Not comparable: A() and B()
```

## Error: Not comparable: f1 and f2

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def f1 = fn () -> ( 1 )
def f2 = fn () -> ( 2 )
f1 < f2
```

```error
Not comparable: f1 and f2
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
;; skip babblebabble, interpreter-lean: expects a front-end error
var b = true
b += false
```

```error
Not a number: b
```

## Error: Not a number: s

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
var s = "hi"
s -= "i"
```

```error
Not a number: s
```

## Error: Cannot assign to field .x through const shared reference

```babble
;; skip babblebabble: expects a front-end error
def Val = record (x: int) ()
var v = Val(1)
v.x += 1
```

```error
Value members are read-only: x
```

## Case 23

```babble
;; skip interpreter-lean: stuck: Not a function: null
def readSafe = fn (b: Box?): int? -> ( b?.v )
def callSafe = fn (b: Box?): int? -> ( b?.get() )
def nilBox: Box? = null
assert(readSafe(null) == null and readSafe(Box(4)) == 4)
assert(callSafe(null) == null and callSafe(Box(5)) == 5)
assert(nilBox?.v == null)
```

## Error: Not nullable: x

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
var x = 5
x?.foo
```

```error
Not nullable: x
```

## Error: Not a scope: opt

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def opt: Box? = Box(1)
opt.v
```

```error
Not a scope: opt
```

## Case 26

```babble
def GBox of T = class (var v: T) () static (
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
;; skip babblebabble, interpreter-lean: expects a front-end error
(5).x = 1
```

```error
Not a scope: (5)
```

## Error: Not a scope: 42

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
42.x = 1
```

```error
Not a scope: 42
```

## Error: No such member: missing

```babble
;; skip babblebabble: expects a front-end error
def c = Box(1)
c.missing = 1
```

```error
No such member: missing
```

## Error: No such member: missing (2)

```babble
;; skip babblebabble: expects a front-end error
def C = class () () static ( def s = 1 )
C.missing = 1
```

```error
No such member: missing
```

## Error: x is private

```babble
;; skip babblebabble: expects a front-end error
def C = class () ( private var x: int = 1 )
def c = C()
c.x = 2
```

```error
x is private
```

## Error: p is private

```babble
;; skip babblebabble: expects a front-end error
def Priv = class (private def p: int) ()
def b = Priv(1)
b.p = 2
```

```error
p is private
```

## Error: No such field in array of char: length (use size())

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def arr = java.lang.String("abc").toCharArray()
arr.length = 5
```

```error
No such field in array of char: length (use size())
```

## Assigning to a field of a const shared value is rejected

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def Cell = class (var v: int) ()
def fb: shared Cell = freeze(Cell(1))
fb.v = 2
```

```error
Cannot assign to field .v through const shared reference
```

## Reading and writing fields through a bounded TypeVar and a generic instance

```babble
def GCell of T = class (var v: T) ()
def setCell of (T: GCell of int) = fn (b: mut T, x: int) -> ( b.v = x )
def b = GCell of int (1)
setCell(b, 9)
assert(b.v == 9)
```

## Selecting a member on an unbounded TypeVar is rejected

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def bad of T = fn (x: T) -> ( x.foo )
```

```error
Not a scope: x
```

## CoreCollection static member errors and sortedset/sortedmap/entry selection

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def bad = sortedset.missing
```

```error
No such name in java.util.SortedSet: missing
```

## Error: No such name in java.util.List: missing

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def bad = (list of int).missing
```

```error
No such name in java.util.List: missing
```

## Error: No such name in java.util.SortedMap: missing

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def bad = sortedmap.missing
```

```error
No such name in java.util.SortedMap: missing
```

## Error: No such name in java.util.Map.Entry: missing

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def bad = entry.missing
```

```error
No such name in java.util.Map.Entry: missing
```

## Interface conformance: incompatible override return type is rejected

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def IFoo = interface ( def get: fn (): int )
def BadFoo = class () implements IFoo ( def get = fn (): string -> ( "no" ) )
```

```error
Type error: expected (): int, got (): string
```

## Inherited default method conformance mismatch against sibling required interface

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def IBase = interface ( def get = fn (): any -> ( 1 ) )
def IReq = interface ( def get: fn (): int )
def BadSub = class () implements IBase, IReq ()
```

```error
Type error: expected (): int, got (): any
```

## Inherited member lookup across multi-level interface hierarchy and Java field selection

```babble
;; skip babblebabble: uses Java classes
;; skip interpreter-lean: stuck: No such name: java
;; skip wasm, native: not portable: java.awt.Point
def IA = interface ( def a = fn (): int -> ( 1 ) )
def IB = interface extends IA ( def b = fn (): int -> ( 2 ) )
def Impl = class () implements IB ()
def p = java.awt.Point(3, 4)
assert(Impl().a() + Impl().b() + p.x + p.y == 10)
```
