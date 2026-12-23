# Interface calls reach every kind of implementation

An interface call reaches the implementation of the receiver's class, whatever kind of class it
is: a record, a class, an `object`, an enum, a class declared inside a function, an inherited
default method or an override of one. On WebAssembly each call goes through the dispatcher of
the interface method, which jumps on the receiver's class id (BIP025-D15).

References: BIP025-D7, BIP025-D15, BIP022

```babble
# babble preamble
def Shape = interface (
    def area: fn (): int
    def describe = fn (): string -> ("area " + this.area())
)
def Named = interface extends Shape (
    def name: fn (): string
)
def Size = enum implements Shape (
    def SMALL; def BIG
    def area = fn (): int -> (if this == Size.SMALL then (1) else (9))
)
def Sq = record (s: int) implements Named (
    def area = fn (): int -> (this.s * this.s)
    def name = fn (): string -> ("sq")
    def describe = fn (): string -> ("square " + this.area())
)
def unit = (class () implements Shape (
    def area = fn (): int -> (1)
))()
def areaOf = fn (s: Shape): int -> (s.area())
```

## One call site reaches a record, an object and an enum

The call `s.area()` in `areaOf` reaches all three.

```babble
assert(areaOf(Size.BIG) == 9)
assert(areaOf(Sq(3)) == 9)
assert(areaOf(unit) == 1)
assert(areaOf(Size.SMALL) + areaOf(Sq(2)) == 5)
```

## An override and an inherited default method answer the same call

```babble
def d: Shape = Sq(2)
assert(d.describe() == "square 4")
def u: Shape = unit
assert(u.describe() == "area 1")
def e: Shape = Size.BIG
assert(e.describe() == "area 9")
```

## A sub-interface call reaches a record

```babble
def n: Named = Sq(4)
assert(n.name() == "sq" and n.area() == 16)
```

## A class declared inside a function is reached on every evaluation

Each call of `scaledArea` declares `Scaled` again, capturing its own `k`.

```babble
def scaledArea = fn (k: int): int -> (
    def Scaled = class (def n: int) implements Shape (
        def area = fn (): int -> (this.n * k)
    )
    areaOf(Scaled(2))
)
assert(scaledArea(5) == 10 and scaledArea(7) == 14)
```
