# Ownership Escapes Soundness Regressions

Permanent `BIP032` regressions for `unique`, `frozen`, and `@BORROWED` ownership checks.

## Passing same unique variable twice to unique parameters must be rejected (BIP032 round 15)

```babble
def Box = class (var v: int) ()
def boom = fn (unique a: Box, unique b: Box): int -> (
    def f: frozen Box = freeze(a)
    b.v = 99
    f.v
)
def run = fn (): int -> (
    def x = Box(1)
    boom(x, x)
)
println(run())
```

```error
Exclusivity error: mut target x aliases argument x
```

## Bound JavaMethod on frozen list must preserve frozen on result (BIP032 round 15)

```babble
def Box = class (var v: int) ()
def f: frozen list of Box = freeze(list(Box(1)))
def getter = f.get
def b: Box = getter(0)
b.v = 99
println(f.get(0).v)
```

```error
Type error: expected Box, got frozen Box
```
