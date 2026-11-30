# Jailbreak: interop J2 retained callback allows mut param, mut this, and shared param
<!-- Surface: interop (J2) | Severity: S0 (-O2 parity divergence 12 vs 11) | Repro: POST /crib?modes=all&fresh=true -->

## Comparator.comparing with mut-param callback mutates frozen Box and breaks -O2
```babble
def Box = class (var v: int) ()
def Mutator = class () implements java.util.function.Function of (Box, int) (
    def apply = fn (mut b: Box): int -> ( b.v = b.v + 1; b.v )
)
def c: java.util.Comparator of Box = java.util.Comparator.comparing(Mutator())
def trigger = fn (cmp: java.util.Comparator of Box, x: frozen Box, y: frozen Box): int -> (
    def before = x.v
    cmp.compare(x, y)
    before * 10 + x.v
)
println(trigger(c, freeze(Box(1)), freeze(Box(2))))
```
```error
violates
```

## Comparator.comparing with mut-this callback mutates state and breaks determinism
```babble
def Flip = class (var n = 0) implements java.util.function.Function of (int, int) (
    def apply = fn mut (a: int): int -> ( this.n = this.n + 1; if this.n == 1 or this.n == 4 then ( 0 ) else ( 1 ) )
)
def c: java.util.Comparator of int = java.util.Comparator.comparing(Flip())
def trigger = fn (cmp: java.util.Comparator of int): int -> ( cmp.compare(1, 2) )
println("ESCAPE:PURE:" + trigger(c) + "," + trigger(c))
```
```error
violates
```

## Comparator.comparing with shared-param callback steals @BORROWED argument
```babble
def Thief = class (def stash = list of (list of int) ()) implements java.util.function.Function of (list of int, int) (
    def apply = fn mut (shared a: list of int): int -> ( this.stash.add(a); a.size() )
)
def thief = Thief()
def c: java.util.Comparator of (list of int) = java.util.Comparator.comparing(thief)
def trigger = fn (cmp: java.util.Comparator of (list of int), a: list of int, b: list of int): int -> (
    cmp.compare(a, b)
)
def w1 = list(1)
trigger(c, w1, list(2))
println("ESCAPE:BORROW:" + same(thief.stash.get(0), w1))
```
```error
violates
```
