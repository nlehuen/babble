# Enum methods and constants, interface default methods, and super

References: `BIP056` (enums: methods, aliases, ordering, value-backed constants, `fromValue`, static blocks), `BIP002` (interfaces, default methods, `super` and `super(I)`), `BIP046-P3` (Babble Core and the Featherweight Babble translation run these cases against each other: enum methods and interface defaults bind `this` to the receiver they are read from).

## Enum methods bind this to their constant

```babble
def Op = enum of int (
    def ADD = 1; def MUL = 2
    def apply = fn (a: int, b: int): int -> ( if this == Op.ADD then ( a + b ) else ( a * b ) )
    def twice = fn (): int -> ( this.value * 2 )
)
assert(Op.ADD.apply(3, 4) == 7 and Op.MUL.apply(3, 4) == 12)
assert(Op.MUL.twice() == 4)
```

## Aliases are the same constant

```babble
def C = enum ( def RED; def GREEN; def VERT = GREEN )
assert(C.VERT == C.GREEN and C.VERT != C.RED)
assert(C.VERT.ordinal == 1)
println(C.VERT)
```

```stdout
GREEN
```

## Ordering and compareTo follow declaration order

```babble
def L = enum ( def LOW; def MID; def HIGH )
assert(L.LOW < L.HIGH and L.HIGH > L.MID and L.MID <= L.MID and L.MID >= L.LOW)
assert(L.HIGH.compareTo(L.LOW) == 2)
```

## Values computed from earlier constants

```babble
def BASE = 10
def V = enum of int ( def A = BASE; def B = A.value * 3; def C = B.value + 1 )
assert(V.C.value == 31 and V.fromValue(30) == V.B and V.fromValue(10) == V.A)
```

## A duplicate value found at run time can be caught

```babble
def same = fn (x: int): int -> ( x )
def r = try ( enum of int ( def A = same(4); def B = same(4) ); 0 ) catch ( 1 )
assert(r == 1)
```

## An uncaught duplicate value

```babble
def same = fn (x: int): int -> ( x )
def D = enum of int ( def A = same(7); def B = 8; def C = same(7) )
```

```error
Duplicate enum value: 7
```

## A static block sees the constants

```babble
def S = enum ( def X; def Y ) static ( def last = Y; def count = Y.ordinal + 1 )
assert(S.last == S.Y and S.count == 2)
```

## Enum fields are read-only

```babble
# skip babblebabble: expects a front-end error
# skip interpreter-lean: expects a compile-time diagnostic
def E = enum ( def A )
E.A.ordinal = 3
```

```diagnostic
error[E0201]: Cannot assign to def member: ordinal
  --> <input>:2:1
   |
 2 | E.A.ordinal = 3
   | ^^^^^^^^^^^^^^^
```

## Enum names print, alone and in records

```babble
def Suit = enum ( def HEARTS; def SPADES )
def Card = record (rank: int, suit: Suit)
println(Card(3, Suit.SPADES))
println(Suit.HEARTS.name)
println(Suit.SPADES.toString())
```

```stdout
Card(rank: 3, suit: SPADES)
HEARTS
SPADES
```

## A default method calls an abstract one through this

```babble
def Shape = interface (
    def area: fn (): int
    def twice = fn (): int -> ( this.area() * 2 )
)
def Sq = class (def s: int) implements Shape ( def area = fn (): int -> ( this.s * this.s ) )
def sh: Shape = Sq(3)
assert(sh.twice() == 18 and Sq(2).twice() == 8)
```

## A class overrides a default and calls it with super

```babble
def Base = interface ( def score = fn (): int -> ( 10 ) )
def Plus = class () implements Base ( def score = fn (): int -> ( super.score() + 1 ) )
assert(Plus().score() == 11)
```

## Diamond defaults are picked with super(I)

```babble
def A = interface ( def v = fn (): int -> ( 1 ) )
def B = interface extends A ( def v = fn (): int -> ( super.v() + 10 ) )
def C = interface extends A ( def v = fn (): int -> ( super.v() + 100 ) )
def D = class () implements B, C ( def v = fn (): int -> ( super(B).v() + super(C).v() ) )
assert(D().v() == 112)
```

## A default is inherited through an extended interface

```babble
def A = interface ( def one = fn (): int -> ( 1 ) )
def B = interface extends A ( def two = fn (): int -> ( this.one() + 1 ) )
def K = class () implements B
assert(K().two() == 2 and K().one() == 1)
```

## Each evaluation of an interface keeps its own captures

```babble
def make = fn (n: int): int -> (
    def I = interface ( def get = fn (): int -> ( n ) )
    def K = class () implements I
    K().get()
)
assert(make(1) == 1 and make(2) == 2)
```

## Assigning an inherited default method

```babble
# skip babblebabble: expects a front-end error
# skip interpreter-lean: expects a compile-time diagnostic
def I = interface ( def m = fn (): int -> ( 1 ) )
def K = class () implements I
def k = K()
k.m = k.m
```

```diagnostic
error[E0103]: Cannot assign method: m
  --> <input>:4:1
   |
 4 | k.m = k.m
   | ^^^^^^^^^
```

## An enum implements an interface

```babble
def HasCode = interface ( def code: fn (): int; def big = fn (): bool -> ( this.code() > 5 ) )
def T = enum of int implements HasCode ( def P = 3; def Q = 9; def code = fn (): int -> ( this.value ) )
assert(not T.P.big() and T.Q.big())
```
