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

## BytesMappedRegion typed LE reads

```babble
def io = import("std/io")
def raw = array of byte (16)
raw.set(0, byte(7)); raw.set(2, byte(1)); raw.set(3, byte(2))
raw.set(14, byte(0x08)); raw.set(15, byte(0x40))
def reg = io.BytesMappedRegion(freeze(move(raw))); def dst = array of byte (2)
print("" + reg.readBytes(0L, dst) + "," + reg.getByte(0L) + "," + reg.getShortLE(2L) + "," + reg.getDoubleLE(8L))
```

```stdout
2,7,513,3.0
```

## BytesMappedRegion bounds errors

```babble
def io = import("std/io")
def reg = io.BytesMappedRegion(array of byte (8)); def dst = array of byte (2)
def b1 = try ( reg.slice(-1L, 2L); false ) catch: io.IoError ( true )
def b2 = try ( reg.readBytes(0L, dst, -1, 1); false ) catch: io.IoError ( true )
def b3 = try ( reg.readBytes(9L, dst, 0, 1); false ) catch: io.IoError ( true )
print("" + b1 + "," + b2 + "," + b3)
```

```stdout
true,true,true
```
