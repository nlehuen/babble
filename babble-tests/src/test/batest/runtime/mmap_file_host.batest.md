# Host 64-bit MappedFile across JVM FFM and Wasm-JS (`BIP033-D11`)

```babble
# babble preamble
def io = import("std/io")
def writeSample = fn io (p: string): void -> (
    def d = array of byte (32)
    d.set(0, byte(9)); d.set(2, byte(2)); d.set(3, byte(1)); d.set(4, byte(4)); d.set(8, byte(8))
    d.set(18, byte(0x50)); d.set(19, byte(0x40)); d.set(30, byte(0x08)); d.set(31, byte(0x40))
    io.fs.writeBytes(p, d)
)
```

```skip
babblebabble: imports std/io; uses Java classes
interpreter-lean: unsupported: 'io'
```

## File mmapRead with io.using deterministic close

```babble
def p = "/tmp/babble_mmap_test.bin"
io.fs.writeBytes(p, array of byte .of(byte(0x78), byte(0x56), byte(0x34), byte(0x12), byte(1), byte(4)))
def res = io.using(io.fs.mmapRead(p), fn io (mf: mut io.MappedFile): string -> (
    def s = mf.slice(4L, 2L)
    "" + mf.size() + "|" + mf.getIntLE(0L) + "|" + s.getByte(0L) + "|" + s.getByte(1L)
))
io.fs.remove(p); print(res)
```

```stdout
6|305419896|1|4
```

## MappedFile typed LE reads and readBytes

```babble
def p = "/tmp/babble_mmap_t1.bin"; writeSample(p)
def out = io.using(io.fs.mmapRead(p), fn io (mf: mut io.MappedFile): string -> (
    def b = array of byte (4)
    "" + mf.readBytes(0L, b) + "|" + mf.getByte(0L) + "|" + mf.getShortLE(2L) + "|" + mf.getLongLE(8L) + "|" + mf.getFloatLE(16L) + "|" + mf.getDoubleLE(24L)
))
io.fs.remove(p); print(out)
```

```stdout
4|9|258|8|3.25|3.0
```

## Sliced MappedRegion typed integer LE reads

```babble
def p = "/tmp/babble_mmap_t2.bin"; writeSample(p)
def out = io.using(io.fs.mmapRead(p), fn io (mf: mut io.MappedFile): string -> (
    def s = mf.slice(0L, 32L)
    "" + s.size() + "|" + s.getShortLE(2L) + "|" + s.getIntLE(4L) + "|" + s.getLongLE(8L)
))
io.fs.remove(p); print(out)
```

```stdout
32|258|4|8
```

## Nested MappedRegion slice float, double, and readBytes

```babble
def p = "/tmp/babble_mmap_t3.bin"; writeSample(p)
def out = io.using(io.fs.mmapRead(p), fn io (mf: mut io.MappedFile): string -> (
    def s2 = mf.slice(0L, 32L).slice(16L, 16L)
    def n = s2.readBytes(0L, array of byte (4), 0, 4)
    "" + n + "|" + s2.getFloatLE(0L) + "|" + s2.getDoubleLE(8L)
))
io.fs.remove(p); print(out)
```

```stdout
4|3.25|3.0
```

## MappedFile empty file and bounds errors

```babble
def p = "/tmp/m_e.bin"; io.fs.writeBytes(p, array of byte (0))
def mf = io.fs.mmapRead(p); def b = array of byte (2)
assert(try ( mf.slice(-1L, 1L); false ) catch: io.IoError ( true ))
assert(try ( mf.readBytes(0L, b, -1, 1); false ) catch: io.IoError ( true ))
assert(try ( mf.readBytes(1L, b, 0, 1); false ) catch: io.IoError ( true ))
mf.close(); io.fs.remove(p)
```

## MappedFile use-after-close raises IoError

```babble
def p = "/tmp/babble_mmap_closed.bin"
io.fs.writeBytes(p, array of byte (4))
def mf = io.fs.mmapRead(p)
def s = mf.slice(0L, 2L)
mf.close()
def r1 = try ( mf.getByte(0L); false ) catch: io.IoError ( true )
def r2 = try ( s.getByte(0L); false ) catch: io.IoError ( true )
io.fs.remove(p); print("" + r1 + "," + r2)
```

```stdout
true,true
```

## Sliced MappedRegion bounds errors on slice and readBytes

```babble
def p = "/tmp/m_s.bin"; io.fs.writeBytes(p, array of byte (8))
def mf = io.fs.mmapRead(p); def s = mf.slice(2L, 4L); def b = array of byte (2)
assert(try ( s.slice(-1L, 1L); false ) catch: io.IoError ( true ))
assert(try ( s.slice(3L, 2L); false ) catch: io.IoError ( true ))
assert(try ( s.readBytes(0L, b, -1, 1); false ) catch: io.IoError ( true ))
mf.close(); io.fs.remove(p)
```

## Mmap left-operand matmul and contiguous row slice (`BIP075-D3`)

```babble
# babble large="writes 32-byte f32 weight file and exercises mmap left-operand GEMV plus contiguous row slice"
def p = "/tmp/babble_mmap_gemv.bin"
def d = array of byte (32)
for i in 0..<8 do (
    def b = java.lang.Float.floatToRawIntBits(float(i + 1))
    d.set(i * 4, byte((b << 24) >> 24)); d.set(i * 4 + 1, byte((b << 16) >> 24))
    d.set(i * 4 + 2, byte((b << 8) >> 24)); d.set(i * 4 + 3, byte(b >> 24))
)
io.fs.writeBytes(p, freeze(d))
def out = io.using(io.fs.mmapRead(p), fn io (mf: mut io.MappedFile): string -> (
    def w = (tensor of (float, 2, 4)).fromMmap(mf, 0L, "f32")
    def y = w.matmul((tensor of (float, 4)).of(1.0f, 2.0f, 3.0f, 4.0f))
    def r1 = w.select(0, 1).contiguous()
    "" + int(y.get(0)) + "," + int(y.get(1)) + "|" + int(r1.get(0)) + "," + int(r1.get(3))
))
io.fs.remove(p); print(out)
```

```stdout
30,70|5,8
```
