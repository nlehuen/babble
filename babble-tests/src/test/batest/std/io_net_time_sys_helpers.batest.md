# Standard Library Layer 2–3 `BIP083-P2` Portable Core Expansions (`std/io`, `std/net`, `std/time`, `std/sys`)

```babble
# babble preamble
def throws = fn io (g: fn io (): any?): bool -> (
    var ok = false
    try (g()) catch _ (ok = true)
    ok
)
```

```skip
interpreter-lean: stuck: No such name: import; unsupported: 'array'; unsupported: 'byte'; unsupported: float literal
```

## `std/io` `DiscardWriter`, `copyWithProgress`, `writeText`, and `BufferedWriter.writeChar`/`writeInt`

```babble
# babble large="tests BIP083-D6 std/io DiscardWriter, copyWithProgress, writeText, and BufferedWriter scalar writers"
# skip babblebabble: imports std/io
def io = import("std/io")
def text = import("std/text")
def dw = io.DiscardWriter()
assert(dw.write(text.encodeUtf8("hello"), 0, 5) == 5)
dw.flush(); dw.close()
assert(throws(fn io (): any? -> (dw.write(text.encodeUtf8("hi"), -1, 1))))
assert(io.discard.write(text.encodeUtf8("abc"), 0, 3) == 3)
def src = io.BytesReader(text.encodeUtf8("0123456789"))
def dst = io.BytesWriter(8)
var calls = 0; var lastTotal = 0L
def copied = io.copyWithProgress(src, dst, fn io (n: long): void -> (calls += 1; lastTotal = n), 4)
assert(copied == 10L and lastTotal == 10L and calls == 3 and dst.toUtf8String() == "0123456789")
def w2 = io.BytesWriter(8)
io.writeText(w2, "hello", true); assert(w2.toUtf8String() == "hello")
def out: mut shared io.BytesWriter = io.BytesWriter(8)
def bw = io.BufferedWriter(out, 4)
bw.writeChar('A'); bw.writeChar('\u20AC'); bw.writeInt(-42); bw.writeChar(':'); bw.writeInt(255, 16); bw.flush()
assert(out.toUtf8String() == "A\u20AC-42:ff")
```

## `std/io` `MappedCursor` LE, BE, alignment, and UTF-8

```babble
# babble large="tests MappedCursor across all LE/BE scalar readers, UTF-8, seek/align/skip, and bounds"
# skip babblebabble: imports std/io
def io = import("std/io")
def text = import("std/text")
def bin = import("std/binary")
def bb = bin.ByteBuf(64)
bb.writeByte(0xFE); bb.writeRawByte(byte(-3))
bb.writeI16LE(-100); bb.writeI16LE(0xBEEF); bb.writeI32LE(-123456); bb.writeI32LE(int.wrap(0xFEDC_BA98L))
bb.writeI64LE(0x0102_0304_0506_0708L); bb.writeF32LE(1.5f); bb.writeF64LE(2.25)
bb.writeI16BE(-200); bb.writeI16BE(0xCAFE); bb.writeI32BE(-654321); bb.writeI32BE(int.wrap(0x89AB_CDEFL))
bb.writeI64BE(0x0807_0605_0403_0201L); bb.writeF32BE(-3.5f); bb.writeF64BE(-4.75)
bb.writeBytes(text.encodeUtf8("hi!"))
def raw = freeze(bb.toBytes())
def reg = io.BytesMappedRegion(raw)
def cur = io.MappedCursor()
assert(cur.pos() == 0L and cur.remaining(reg) == long(raw.size()))
assert(cur.readU8(reg) == 0xFE and cur.readI8(reg) == -3 and cur.readI16LE(reg) == -100 and cur.readU16LE(reg) == 0xBEEF)
assert(cur.readI32LE(reg) == -123456 and cur.readU32LE(reg) == 0xFEDC_BA98L and cur.readI64LE(reg) == 0x0102_0304_0506_0708L)
assert(cur.readF32LE(reg) == 1.5f and cur.readF64LE(reg) == 2.25 and cur.readI16BE(reg) == -200 and cur.readU16BE(reg) == 0xCAFE)
assert(cur.readI32BE(reg) == -654321 and cur.readU32BE(reg) == 0x89AB_CDEFL and cur.readI64BE(reg) == 0x0807_0605_0403_0201L)
assert(cur.readF32BE(reg) == -3.5f and cur.readF64BE(reg) == -4.75 and cur.readUtf8(reg, 3) == "hi!" and cur.remaining(reg) == 0L)
cur.seek(1L); cur.alignTo(4L); assert(cur.pos() == 4L); cur.alignTo(4L); cur.alignTo(1L); cur.skip(2L); assert(cur.pos() == 6L)
assert(throws(fn io (): any? -> (cur.seek(-1L))) and throws(fn io (): any? -> (cur.readBytes(reg, 9999))))
```

## `std/net` `Url.resolve` and `resolveUrl` (RFC 3986)

```babble
# babble large="tests RFC 3986 Url.resolve and resolveUrl across absolute, scheme-relative, root, dot-segment, query, fragment, and IPv6 cases"
# skip babblebabble: imports std/net
def net = import("std/net")
def base = "https://example.com:8443/a/b/c?x=1#frag"
assert(net.resolveUrl(base, "https://other.org/z") == "https://other.org/z")
assert(net.resolveUrl(base, "//cdn.example.org/p.bin") == "https://cdn.example.org/p.bin")
assert(net.resolveUrl(base, "/root/file.gguf?v=2") == "https://example.com:8443/root/file.gguf?v=2")
assert(net.resolveUrl(base, "../d/./e.txt") == "https://example.com:8443/a/d/e.txt")
assert(net.resolveUrl(base, "sub/") == "https://example.com:8443/a/b/sub/")
assert(net.resolveUrl(base, "?q=new") == "https://example.com:8443/a/b/c?q=new")
assert(net.resolveUrl(base, "#sec2") == "https://example.com:8443/a/b/c?x=1#sec2")
assert(net.resolveUrl(base, "") == base and net.resolveUrl("not-a-url", "/x") == "/x")
def v6 = net.parseUrl("http://[::1]:8080/dir/index")
assert(v6 != null and v6.resolve("/next") == "http://[::1]:8080/next")
```

## `std/time` `Duration.inMillisDouble`/`inSecondsDouble`, `Stopwatch`, `stopwatch`, and `measure`

```babble
# babble large="tests Duration double conversions, Stopwatch elapsed/lap/reset, and time.measure"
# skip babblebabble: imports std/time
def time = import("std/time")
def d = time.Duration.fromNanos(1_500_000_000L)
assert(d.inMillisDouble() == 1500.0 and d.inSecondsDouble() == 1.5)
def clk: mut shared time.FakeClock = time.FakeClock()
def sw = time.stopwatch(clk)
clk.advance(time.Duration.millis(250L))
assert(sw.elapsed().inMillis() == 250L and sw.elapsedMillis() == 250.0)
def lap1 = sw.lap(); assert(lap1.inMillis() == 250L and sw.elapsed().isZero())
clk.advance(time.Duration.millis(50L)); sw.reset(); assert(sw.elapsed().isZero())
def (res, dur) = time.measure(fn io (): int -> (clk.advance(time.Duration.millis(12L)); 42), clk)
assert(res == 42 and dur.inMillis() == 12L)
```

## `std/sys` `Random` interface, `Rng.nextFloat`, `Lcg32` full parity, and state save/restore

```babble
# babble large="tests Random interface dispatch across Rng and Lcg32 plus Lcg32 getState/reset"
def sys = import("std/sys")
def sample = fn (r: mut sys.Random): bool -> (
    def f = r.nextFloat(); def d = r.nextDouble(); def b = r.nextIntBound(10)
    def _ = r.nextBool(); def rg = r.nextRange(2.0, 5.0)
    f >= 0.0f and f < 1.0f and d >= 0.0 and d < 1.0 and b >= 0 and b < 10 and rg >= 2.0 and rg < 5.0
)
assert(sample(sys.Rng(77L)))
def lcg = sys.Lcg32(1234); assert(sample(lcg))
def saved = lcg.getState(); def a1 = lcg.nextInt(); def a2 = lcg.nextInt()
lcg.reset(saved); assert(lcg.nextInt() == a1 and lcg.nextInt() == a2)
assert(throws(fn io (): any? -> (lcg.nextIntBound(0))))
```

## Non-inlined `std/io`, `std/net`, `std/time`, and `std/sys` core branches (`literally`)

```babble
# babble large="exercises non-inlined core methods and edge guards across io_core, net_core, time_core, and sys_core"
# skip babblebabble: imports std/io, std/net, std/time
def io = import("std/io")
def net = import("std/net")
def time = import("std/time")
def sys = import("std/sys")
def text = import("std/text")

literally (
    # io_core: DiscardWriter, writeText, copyWithProgress, BytesMappedRegion, MappedCursor, Path.toString
    def dw = io.DiscardWriter()
    assert(dw.write(text.encodeUtf8("abc")) == 3)
    assert(throws(fn io (): any? -> (literally (dw.write(text.encodeUtf8("ab"), 0, 9)))))
    def w = io.BytesWriter(4)
    io.writeText(w, "ok"); io.writeText(w, "!", true); assert(w.toUtf8String() == "ok!")
    def src = io.BytesReader(text.encodeUtf8("hello"))
    def dst = io.BytesWriter(4)
    assert(io.copyWithProgress(src, dst, fn io (n: long): void -> (null), 0) == 5L)
    assert(io.Path("/a/b").toString() == "/a/b")
    def raw = freeze(text.encodeUtf8("ABCDEFGH"))
    def reg = io.BytesMappedRegion(raw)
    def sub = reg.slice(2L, 4L); assert(sub.size() == 4L)
    assert(throws(fn io (): any? -> (literally (io.BytesMappedRegion(raw, -1L, 2L)))))
    assert(throws(fn io (): any? -> (literally (io.BytesMappedRegion(raw, 4L, 10L)))))
    assert(throws(fn io (): any? -> (literally (reg.slice(-1L, 2L)))) and throws(fn io (): any? -> (literally (reg.slice(6L, 5L)))))
    assert(throws(fn io (): any? -> (literally (reg.getByte(-1L)))))
    def cur = io.MappedCursor()
    assert(cur.pos() == 0L and cur.readBytes(reg, 0).size() == 0)
    cur.seek(1L); cur.skip(2L); cur.alignTo(4L); assert(cur.pos() == 4L)
    assert(throws(fn io (): any? -> (literally (cur.seek(-1L)))) and throws(fn io (): any? -> (literally (cur.readBytes(reg, -1)))))

    # net_core: SocketAddr.toString, HttpResponse.bodyBytes, Url.resolve edge branches
    assert(net.SocketAddr("127.0.0.1", 8080).toString() == "127.0.0.1:8080")
    def r0 = net.HttpResponse(200, map(), text.encodeUtf8("hi"))
    assert(r0.bytes().size() == 2)
    def u = net.parseUrl("https://example.com/a/b")!
    assert(u.resolve("foo!bar:baz") == "https://example.com/a/foo!bar:baz")
    assert(u.resolve("../../..") == "https://example.com/")
    assert(u.resolve("c?q=1#f") == "https://example.com/a/c?q=1#f")
    assert(u.resolve("c#f?q") == "https://example.com/a/c#f?q")
    assert(u.resolve("#onlyfrag") == "https://example.com/a/b#onlyfrag")
    def uNoSlash = net.parseUrl("https://example.com")!
    assert(uNoSlash.resolve("rel") == "https://example.com/rel")

    # time_core: Duration, Instant, FakeClock, Stopwatch
    def d1 = time.Duration.fromNanos(2_000_000_000L)
    def d2 = time.Duration.fromNanos(-500_000_000L)
    assert(d1.inNanos() == 2_000_000_000L and d1.inMicros() == 2_000_000L and d1.inMillis() == 2000L and d1.inSeconds() == 2L)
    assert(d1.inMillisDouble() == 2000.0 and d1.inSecondsDouble() == 2.0 and not d1.isZero() and not d1.isNegative())
    assert(time.Duration.ZERO.isZero() and d2.isNegative())
    assert(d1.plus(d2).inMillis() == 1500L and d1.minus(d2).inMillis() == 2500L and d1.times(2L).inSeconds() == 4L and d1.floorDiv(2L).inSeconds() == 1L)
    def clk: mut shared time.FakeClock = time.FakeClock()
    clk.setEpochMillis(12345L); assert(clk.epochMillis() == 12345L)
    def t0 = clk.now(); clk.sleep(time.Duration.ZERO); clk.sleep(time.Duration.millis(10L))
    def t1 = clk.now(); assert(t1.since(t0).inMillis() == 10L)
    assert(t0.plus(d1).minus(d1).since(t0).isZero())
    def sw = time.stopwatch(clk); clk.advance(time.Duration.millis(5L)); assert(sw.elapsedMillis() == 5.0 and sw.lap().inMillis() == 5L)
    sw.reset(); assert(sw.elapsed().isZero())

    # sys_core: Lcg32 full sign/bool coverage, SystemAllocator, BumpArena
    def lcg = sys.Lcg32.forRow(42, 3)
    var sawPos = false; var sawNeg = false; var sawT = false; var sawF = false
    for _ in 0..<24 do (
        def v = lcg.nextInt()
        if v < 0 then (sawNeg = true) else (sawPos = true)
        if lcg.nextBool() then (sawT = true) else (sawF = true)
        if lcg.nextBool() then (sawT = true) else (sawF = true)
        def d = lcg.nextDouble(); def f = lcg.nextFloat()
        assert(d >= 0.0 and d < 1.0 and f >= 0.0f and f < 1.0f)
    )
    assert(sawPos and sawNeg and sawT and sawF)
    def st = lcg.getState(); lcg.reset(st); assert(lcg.getState() == st)
    def alloc = sys.SystemAllocator()
    def mb = alloc.alloc(16); alloc.free(mb)
    def arena = sys.BumpArena(sys.HeapMemoryBuffer(array of byte (64)))
    def _a = arena.allocOffset(16); assert(arena.used() >= 16); arena.reset(); assert(arena.used() == 0)
)
```
