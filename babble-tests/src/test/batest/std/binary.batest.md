# Layer 1 `std/binary` (`BIP083-D2`)

```babble
# babble preamble
def bin = import("std/binary")
def throws = fn io (g: fn io (): any?): bool -> (
    var ok = false
    try (g()) catch _ (ok = true)
    ok
)
```

```skip
interpreter-lean: stuck: No such name: import; unsupported: 'array'; unsupported: 'byte'
```

## `packFourCC` and `unpackFourCC`

```babble
def tag = bin.packFourCC("IWAD")
assert(bin.unpackFourCC(tag) == "IWAD" and bin.unpackFourCC(bin.packFourCC("AB")) == "AB")
assert(bin.unpackFourCC(bin.packFourCC("")) == "")
def buf = bin.ByteBuf(8)
buf.writeI32LE(tag)
def raw = buf.toBytes()
assert(raw.getI32LE(0) == tag and raw.getU8(0) == int('I') and raw.getU8(3) == int('D'))
```

## `ByteBuf` and `BinaryReader` LE integer and float roundtrip

```babble
# babble large="tests full LE roundtrip across u8/i8/i16/u16/u24/i32/u32/i64/f32/f64"
def b = bin.ByteBuf(4)
assert(b.isEmpty() and b.size() == 0)
b.writeByte(0xFE); b.writeRawByte(byte(-5))
b.writeI16LE(-1234); b.writeI16LE(0xBEEF); b.writeU24LE(0x123456)
b.writeI32LE(-0x1234_5678); b.writeI32LE(int.wrap(0xFEDC_BA98L))
b.writeI64LE(0x0102_0304_0506_0708L); b.writeF32LE(1.5f); b.writeF64LE(3.141592653589793)
def r = bin.BinaryReader(b.toBytes())
assert(r.readU8() == 0xFE and r.readI8() == -5)
assert(r.readI16LE() == -1234 and r.readU16LE() == 0xBEEF and r.readU24LE() == 0x123456)
assert(r.readI32LE() == -0x1234_5678 and r.readU32LE() == 0xFEDC_BA98L)
assert(r.readI64LE() == 0x0102_0304_0506_0708L and r.readF32LE() == 1.5f and r.readF64LE() == 3.141592653589793)
assert(r.remaining() == 0 and not r.failed())
```

## `ByteBuf` and `BinaryReader` BE integer, float, fixed ASCII, and `writeBuf` roundtrip

```babble
# babble large="tests full BE roundtrip plus fixed ASCII and writeBuf"
def b = bin.ByteBuf(8)
b.writeI16BE(-2345); b.writeI16BE(0xCAFE); b.writeU24BE(0x654321)
b.writeI32BE(0x1234_5678); b.writeI32BE(int.wrap(0x89AB_CDEFL))
b.writeI64BE(0x0807_0605_0403_0201L); b.writeF32BE(-2.25f); b.writeF64BE(-2.718281828459045)
b.writeFixedAscii("E1M1", 8); b.writeFixedAscii("LONGNAME99", 4); b.writeFixedAscii("x", 0)
def ex = bin.ByteBuf(8); ex.writeBytes((array of byte).of(byte(10), byte(20), byte(30)), 1, 2)
b.writeBuf(ex); b.writeBuf(bin.ByteBuf())
def r = bin.BinaryReader(b.toBytes())
assert(r.readI16BE() == -2345 and r.readU16BE() == 0xCAFE and r.readU24BE() == 0x654321)
assert(r.readI32BE() == 0x1234_5678 and r.readU32BE() == 0x89AB_CDEFL)
assert(r.readI64BE() == 0x0807_0605_0403_0201L and r.readF32BE() == -2.25f and r.readF64BE() == -2.718281828459045)
assert(r.readFixedAscii(8) == "E1M1" and r.readFixedAscii(4) == "LONG")
def tail = r.readBytes(2)
assert(tail.size() == 2 and tail.get(0) == byte(20) and tail.get(1) == byte(30) and not r.failed())
```

## `ByteBuf` accessors, `sliceView`, `copyTo`, `clear`, and bounds errors

```babble
# babble large="tests ByteBuf get/set/sliceView/copyTo/clear and every bounds error guard"
def b = bin.ByteBuf(8)
b.writeBytes((array of byte).of(byte(1), byte(2), byte(3), byte(4)))
b.writeBytes((array of byte).of(byte(9)), 0, 0)
assert(b.get(1) == byte(2))
b.set(1, byte(42))
def sl = b.sliceView(1, 2)
assert(sl.size() == 2 and sl.get(0) == byte(42) and sl.get(1) == byte(3))
def dst = array of byte (4)
b.copyTo(1, dst, 1, 2); b.copyTo(0, dst, 0, 0)
assert(dst.get(1) == byte(42) and dst.get(2) == byte(3))
assert(throws(fn io (): any? -> (b.ensure(-1))) and throws(fn io (): any? -> (b.get(-1))) and throws(fn io (): any? -> (b.get(4))))
assert(throws(fn io (): any? -> (b.set(-1, byte(0)))) and throws(fn io (): any? -> (b.set(4, byte(0)))))
assert(throws(fn io (): any? -> (b.sliceView(-1, 1))) and throws(fn io (): any? -> (b.sliceView(2, 5))))
assert(throws(fn io (): any? -> (b.writeBytes((array of byte).of(byte(1)), 0, 5))) and throws(fn io (): any? -> (b.copyTo(-1, dst, 0, 1))))
b.clear(); assert(b.isEmpty() and b.size() == 0)
```

## `BinaryReader` `skip`, `alignTo`, sub-slice, and sticky failure semantics

```babble
# babble large="tests BinaryReader sub-slice, alignment, and sticky failure defaults across all readers"
def data = freeze((array of byte).of(byte(0), byte(1), byte(2), byte(3), byte(4), byte(5), byte(6), byte(7)))
def r = bin.BinaryReader(data, 1, 6)
assert(r.pos() == 0 and r.hasBytes(4) and r.readU8() == 1)
r.alignTo(4); assert(r.pos() == 4); r.alignTo(4); r.alignTo(1); r.skip(1)
assert(r.readU8() == 6 and not r.failed())
assert(r.readU8() == 0 and r.failed())
assert(r.readI8() == 0 and r.readI16LE() == 0 and r.readI16BE() == 0 and r.readU16LE() == 0 and r.readU16BE() == 0)
assert(r.readU24LE() == 0 and r.readU24BE() == 0 and r.readI32LE() == 0 and r.readI32BE() == 0)
assert(r.readU32LE() == 0L and r.readU32BE() == 0L and r.readI64LE() == 0L and r.readI64BE() == 0L)
assert(r.readF32LE() == 0.0f and r.readF32BE() == 0.0f and r.readF64LE() == 0.0 and r.readF64BE() == 0.0)
assert(r.readBytes(2).size() == 0 and r.readFixedAscii(4) == "")
assert(bin.BinaryReader(data, -1, 4).failed() and bin.BinaryReader(data, 5, 10).failed())
```

## `BinaryReader` rejects byte counts close to `2^31`

```babble
def reader = fn (): mut unique bin.BinaryReader -> (
    def r = bin.BinaryReader(freeze((array of byte).of(byte(1), byte(2), byte(3), byte(4))))
    r.skip(1)
    r
)
def r = reader()
assert(not r.hasBytes(2_147_483_647) and r.hasBytes(3) and not r.failed())
r.skip(2_147_483_647); assert(r.failed() and r.pos() == 1 and r.remaining() == 3)
```

## `BinaryReader` reads and windows with lengths close to `2^31`

```babble
def data = freeze((array of byte).of(byte(1), byte(2)))
def huge = 2_147_483_647
def rb = bin.BinaryReader(data); rb.skip(1); assert(rb.readBytes(huge).size() == 0 and rb.failed())
def ra = bin.BinaryReader(data); ra.skip(1); assert(ra.readFixedAscii(huge) == "" and ra.failed())
def rw = bin.BinaryReader(data, 1, huge); assert(rw.failed() and rw.remaining() == 0)
```

## `ForwardBitWriter` and `ForwardBitReader` roundtrip & underflow

```babble
# babble large="tests LSB-first ForwardBitWriter/Reader roundtrip including 32-bit values and underflow"
def out = bin.ByteBuf(16)
def bw = bin.ForwardBitWriter()
bw.writeBits(out, 0, 0); bw.writeBits(out, 0b101, 3); bw.writeBits(out, 0xAB, 8)
bw.writeBits(out, 0x1234_5678, 32); bw.writeBits(out, 0b11, 2)
bw.flush(out); bw.flush(out)
def raw = out.toBytes()
def br = bin.ForwardBitReader()
def view = raw.slice(0..<raw.size())
assert(br.readBits(view, 0) == 0 and br.readBits(view, 3) == 0b101 and br.readBits(view, 8) == 0xAB)
assert(br.readBits(view, 32) == 0x1234_5678 and br.readBits(view, 2) == 0b11)
assert(br.bitsRead() == 45 and br.bytesRead() == 6)
assert(br.readBits(view, -1) == null and br.readBits(view, 33) == null and br.readBits(view, 16) == null)
```

## `ByteRingBuffer` wrap-around, overwrite, lazy growth, and reset

```babble
# babble large="tests ByteRingBuffer wrap-around, >=cap overwrite, lazy growth, reset shrink, and bounds"
def rb = bin.ByteRingBuffer(8)
assert(rb.capacity() == 8 and rb.size() == 0)
rb.append((array of byte).of(byte(1), byte(2), byte(3), byte(4), byte(5)))
assert(rb.size() == 5 and rb.getBack(1) == byte(5) and rb.getBack(5) == byte(1))
rb.append((array of byte).of(byte(6), byte(7), byte(8), byte(9), byte(10)))
assert(rb.size() == 8 and rb.getBack(1) == byte(10) and rb.getBack(8) == byte(3))
rb.append((array of byte).of(byte(20), byte(21), byte(22), byte(23), byte(24), byte(25), byte(26), byte(27), byte(28), byte(29)))
assert(rb.size() == 8 and rb.getBack(1) == byte(29) and rb.getBack(8) == byte(22))
assert(throws(fn io (): any? -> (rb.getBack(0))) and throws(fn io (): any? -> (rb.getBack(9))))
def big = bin.ByteRingBuffer(100_000)
def chunk = array of byte (50_000); chunk.fill(byte(7))
big.append(chunk); big.append(chunk)
assert(big.size() == 100_000 and big.getBack(1) == byte(7))
big.reset(256); big.append(chunk, 0, 0)
assert(big.size() == 0 and big.capacity() == 256)
```

## Non-inlined `std/binary` coverage (`literally`)

```babble
# babble large="exercises small std/binary helpers and edge bounds guards inside literally to prevent -O1 inlining"
literally (
    assert(bin.packFourCC("IWAD") != 0 and bin.packFourCC("A") == int('A') and bin.packFourCC("") == 0)
    def b = bin.ByteBuf()
    assert(b.isEmpty() and b.size() == 0)
    b.writeBytes((array of byte).of(byte(1), byte(2), byte(3)))
    assert(not b.isEmpty() and b.size() == 3 and b.get(1) == byte(2))
    b.set(1, byte(9)); assert(b.get(1) == byte(9))
    def sl = b.sliceView(0, 2); assert(sl.size() == 2 and b.toBytes().size() == 3)
    def dst = array of byte (3)
    assert(throws(fn io (): any? -> (literally (b.get(-1)))) and throws(fn io (): any? -> (literally (b.get(3)))))
    assert(throws(fn io (): any? -> (literally (b.set(-1, byte(0))))) and throws(fn io (): any? -> (literally (b.set(3, byte(0))))))
    assert(throws(fn io (): any? -> (literally (b.sliceView(-1, 1)))) and throws(fn io (): any? -> (literally (b.sliceView(0, -1)))) and throws(fn io (): any? -> (literally (b.sliceView(2, 5)))))
    assert(throws(fn io (): any? -> (literally (b.writeBytes(dst, -1, 1)))) and throws(fn io (): any? -> (literally (b.writeBytes(dst, 2, 5)))))
    assert(throws(fn io (): any? -> (literally (b.copyTo(0, dst, -1, 1)))) and throws(fn io (): any? -> (literally (b.copyTo(0, dst, 0, -1)))) and throws(fn io (): any? -> (literally (b.copyTo(2, dst, 0, 2)))) and throws(fn io (): any? -> (literally (b.copyTo(0, dst, 2, 2)))))
    b.clear(); assert(b.isEmpty())

    def data = freeze((array of byte).of(byte(1), byte(2), byte(3), byte(4)))
    def r = bin.BinaryReader(data)
    assert(r.pos() == 0 and r.remaining() == 4 and r.hasBytes(4) and not r.hasBytes(-1) and not r.hasBytes(5) and not r.failed())
    r.skip(-1); assert(r.failed() and not r.hasBytes(0))
    def rBad1 = bin.BinaryReader(data, 99, 1); assert(rBad1.failed())
    def rBad2 = bin.BinaryReader(data, 1, -2); assert(rBad2.remaining() == 3)

    def br = bin.ForwardBitReader()
    def v = data.slice(0..<4)
    br.refill(v); assert(br.readBits(v, 4) == 1 and br.bitsRead() == 4 and br.bytesRead() == 1)

    def rb0 = bin.ByteRingBuffer()
    def rbNeg = bin.ByteRingBuffer(-5)
    assert(rb0.size() == 0 and rb0.capacity() == 0 and rbNeg.capacity() == 0)
    rb0.append(data); rb0.reset(); assert(rb0.size() == 0)
)
```
