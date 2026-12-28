# BIP077-I1: Truncating scalar wrap, unsigned widening, and direct byte-array binary ops

```skip
interpreter-lean: unsupported: 'byte'; unsupported: 'array'; expects a compile-time diagnostic
```

## byte.wrap, short.wrap, int.wrap basic and boundary values

```babble
def b1: byte = byte.wrap(200)
def b2: byte = byte.wrap(-129)
def b3: byte = byte.wrap(0x123456789AL)
def s1: short = short.wrap(40000)
def s2: short = short.wrap(-32769L)
def i1: int = int.wrap(0x1_0000_002AL)
def i2: int = int.wrap(-0x1_0000_0001L)
println(int(b1), ",", int(b2), ",", int(b3))
println(int(s1), ",", int(s2), ",", i1, ",", i2)
```

```stdout
-56,127,-102
-25536,32767,42,-1
```

## Scalar wrap is nothrow and accepts int | long union

```babble
def wrapUnion = fn nothrow (v: int | long): int -> (
    byte.wrap(v).toUnsignedInt() + short.wrap(v).toUnsignedInt()
)
println(wrapUnion(0x12345), ",", wrapUnion(0x1_0001_00FFL))
```

```stdout
9098,510
```

## toUnsignedInt returns BIP047 bounded scalars

```babble
def lut = array of int (256, fn (i: int): int -> (i * 3))
def lookup = fn nothrow (b: byte): int -> (
    def u: int(0..255) = b.toUnsignedInt()
    u
)
def lookupShort = fn nothrow (s: short): int -> (
    def u: int(0..65535) = s.toUnsignedInt()
    u
)
def b = byte.wrap(255)
def s = short.wrap(-1)
println(lookup(b), ",", lut.get(b.toUnsignedInt()), ",", lookupShort(s))
```

```stdout
255,765,65535
```

## Direct little-endian binary reads and writes on array of byte

```babble
def b = array of byte (32)
b.setI16LE(0, -12345)
b.setI32LE(4, 0x12345678)
b.setI64LE(12, 0x0102030405060708L)
b.setF32LE(20, 3.25f)
b.setF64LE(24, -12.5)
println(b.getU8(0), ",", b.getI16LE(0), ",", b.getU16LE(0), ",", b.getI32LE(4))
println(b.getI64LE(12), ",", b.getF32LE(20), ",", b.getF64LE(24))
```

```stdout
199,-12345,53191,305419896
72623859790382856,3.25,-12.5
```

## Direct big-endian binary reads and writes on array of byte

```babble
def b = array of byte (32)
b.setI16BE(0, -12345)
b.setI32BE(4, 0x12345678)
b.setI64BE(12, 0x0102030405060708L)
b.setF32BE(20, 3.25f)
b.setF64BE(24, -12.5)
println(b.getU8(0), ",", b.getI16BE(0), ",", b.getU16BE(0), ",", b.getI32BE(4))
println(b.getI64BE(12), ",", b.getF32BE(20), ",", b.getF64BE(24))
```

```stdout
207,-12345,53191,305419896
72623859790382856,3.25,-12.5
```

## Byte binary ops reject out-of-bounds offsets cleanly

```babble
def b = array of byte (3)
var caught = 0
try (discard(b.getI32LE(0))) catch (caught += 1)
try (discard(b.getI32BE(0))) catch (caught += 1)
try (discard(b.getU16LE(2))) catch (caught += 1)
try (discard(b.getU8(-1))) catch (caught += 1)
try (b.setI32BE(0, 1)) catch (caught += 1)
println(caught)
```

```stdout
5
```

## Byte binary write methods require mut array of byte

```babble
# skip babblebabble: accepts an invalid program
def writeConst = fn (b: array of byte): void -> (
    b.setI32LE(0, 1)
)
```

```diagnostic
error[E0306]: Cannot call mut method setI32LE on const borrowed value
  --> <input>:2:5
   |
 2 |     b.setI32LE(0, 1)
   |     ^^^^^^^^^^^^^^^^
```
