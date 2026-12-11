# Inlined widening and boxing conversion chain folding

Covers `HirConstFolder.tryFoldWiden` and `tryFoldConvert` (identity, bool/char const, box/unbox cancellation, and lossless widening chains) at `-O1`.

```skip
interpreter-lean: unsupported: type byte; unsupported: char literal
```

## Inlined implicit widening chains across byte, short, int, long, and double

```babble
def b2i = fn (b: byte): int -> (b)
def b2s = fn (b: byte): short -> (b)
def i2d = fn (x: int): double -> (x)
def chain = fn (b: byte, x: int): double -> (
    def l1: long = b2i(b); def d1: double = b2i(b)
    def d2: double = b2s(b); def d3: double = i2d(b2i(b))
    l1 + d1 + d2 + d3 + double(x)
)
assert(chain(byte(2), 4) == 12.0)
```

## Inlined box/unbox cancellation and constant bool/char conversion folding

```babble
def idA = fn (v: any): any -> (v)
def unI = fn (x: int): int -> (idA(x) as int)
def unB = fn (v: any): bool -> (v as bool)
def unC = fn (v: any): char -> (v as char)
def f = fn (x: int, fl: bool): int -> (
    unI(x + 1) + (if unB(true) and (if true then (fl) else (false)) then (1) else (0)) + (if unC('a') == 'a' then (2) else (0))
)
assert(f(5, true) == 9 and f(5, false) == 8)
```
