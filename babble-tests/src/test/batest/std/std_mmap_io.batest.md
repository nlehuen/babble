# Standard Library: Portable 64-bit BytesMappedRegion (`BIP033-D11`)

```skip
babblebabble: imports std/io
interpreter-lean: unsupported: 'io'
```

## BytesMappedRegion little-endian reads and slices

```babble
def io = import("std/io")
def reg = io.BytesMappedRegion(array of byte .of(byte(0x44), byte(0x33), byte(0x22), byte(0x11), byte(0), byte(0), byte(0x50), byte(0x40)))
def sub = reg.slice(4L, 4L)
def dst = array of byte (4)
assert(sub.readBytes(0L, dst, 0, 4) == 4)
print(reg.size(), "|", reg.getIntLE(0L), "|", sub.getFloatLE(0L))
```

```stdout
8|287454020|3.25
```
