# Bounded-scalar branch joins (BIP099-D6)

## Clamped if-expression preserves bounded scalar through unannotated local

```babble
def clampByte = fn (raw: int): int(0..255) -> (
    def clamped = if raw < 0 then (0) else if raw > 255 then (255) else (raw)
    clamped
)

assert(clampByte(-10) == 0)
assert(clampByte(42) == 42)
assert(clampByte(999) == 255)
```

## Direct return and disjoint bounded-scalar if joins preserve exact bounds

```babble
def clampDirect = fn (raw: int): int(0..255) -> (
    if raw < 0 then (0) else if raw > 255 then (255) else (raw)
)

def disjoint = fn (f: bool, a: int(1..3), b: int(7..9)): int(1..9, != 4, != 5, != 6) -> (
    def p = if f then (a) else (b)
    p
)

assert(clampDirect(128) == 128)
assert(disjoint(true, 2, 8) == 2 and disjoint(false, 2, 8) == 8)
```

## Match arms preserve bounded scalar through unannotated local

```babble
# skip interpreter-lean: unsupported: 'match'
def matchBounds = fn (x: int): int(0..10) -> (
    def y = match x
        case < 0 then (0)
        case > 10 then (10)
        else (x)
    y
)

assert(matchBounds(-5) == 0 and matchBounds(6) == 6 and matchBounds(50) == 10)
```
