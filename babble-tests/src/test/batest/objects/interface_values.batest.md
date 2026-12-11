# Interface values: dispatch, late member reads, joins and `super` chains

References: `BIP002` (interfaces, default methods, `super` dispatch), `BIP046-P3` (Babble Core and the Featherweight Babble translation run these cases against each other: an interface value is a view of its instance, whose getters read the instance's members when called).

## A default method dispatches to the class's override through `this`

```babble
def Greet = interface (
    def name: fn (): string
    def hi = fn (): string -> ( "hi " + this.name() )
)
def Ann = class () implements Greet ( def name = fn (): string -> ( "Ann" ) )
def Bob = class () implements Greet (
    def name = fn (): string -> ( "Bob" )
    def hi = fn (): string -> ( "yo " + this.name() )
)
def a: Greet = Ann()
def b: Greet = Bob()
println(a.hi() + ", " + b.hi())
```

```stdout
hi Ann, yo Bob
```

## An interface value reads its instance's members when called

```babble
def Counter = interface ( def count: fn (): int )
def Tally = class () implements Counter (
    var n = 0
    def count = fn (): int -> ( this.n )
)
def t = Tally()
def c: Counter = t
t.n = 2
println(c.count())
t.n += 1
println(c.count())
```

```stdout
2
3
```

## Interface-typed variables and fields hold instances of any implementing class

```babble
def Shape = interface ( def area: fn (): int )
def Sq = class (def s: int) implements Shape ( def area = fn (): int -> ( this.s * this.s ) )
def Rc = record (w: int) implements Shape ( def area = fn (): int -> ( this.w ) )
def Hold = class (var shape: Shape) ()
var cur: Shape = Sq(5)
def h = Hold(Sq(3))
cur = Rc(7)
println(h.shape.area() + cur.area())
h.shape = Sq(4)
println(h.shape.area())
```

```stdout
16
16
```

## A conditional's branches join into an interface-typed result

```babble
def Shape = interface ( def area: fn (): int )
def Sq = class (def s: int) implements Shape ( def area = fn (): int -> ( this.s * this.s ) )
def Rc = record (w: int, h: int) implements Shape ( def area = fn (): int -> ( this.w * this.h ) )
def pick = fn (big: bool): Shape -> ( if big then ( Sq(10) ) else ( Rc(1, 2) ) )
println(pick(true).area() + pick(false).area())
```

```stdout
102
```

## `super` chains through a diamond of interfaces

```babble
def B = interface ( def who = fn (): string -> ( "b" ) )
def L = interface extends B ( def who = fn (): string -> ( "L<" + super.who() + ">" ) )
def R = interface extends B ( def who = fn (): string -> ( "R<" + super.who() + ">" ) )
def LR = class () implements L, R (
    def who = fn (): string -> ( super(L).who() + super(R).who() )
)
def x: B = LR()
println(x.who())
```

```stdout
L<b>R<b>
```

## An inherited default reads the interface's static members

```babble
def Scaled = interface (
    def raw: fn (): int
    def scaled = fn (): int -> ( this.raw() * Scaled.factor )
) static (
    def factor = 10
)
def Seven = class () implements Scaled ( def raw = fn (): int -> ( 7 ) )
def s: Scaled = Seven()
println(s.scaled() + Seven().scaled())
```

```stdout
140
```

## Reading a member through an interface value before its definition throws

```babble
def Sized = interface ( def size: int )
def peek = fn (s: Sized): int -> ( s.size )
def Late = class () implements Sized ( def first = peek(this); def size = 3 )
def r = try ( Late(); "built" ) catch then ( "caught" )
println(r)
```

```stdout
caught
```
