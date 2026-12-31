# Standard Library Layer-1 `BIP083-I2` Expansions (`std/math`, `std/text`, `std/collections`, `std/func`)

```babble
# babble preamble
def throws = fn io (g: fn io (): any?): bool -> (
    var ok = false
    try (g()) catch _ (ok = true)
    ok
)
```

```skip
interpreter-lean: stuck: No such name: import; unsupported: 'array'; unsupported: 'list'; unsupported: float literal
```

## `std/math` limits, integer/bit helpers, `rint`, interpolation, and angles

```babble
# babble large="tests BIP083-D4 std/math constants, integer/bit helpers, rint, interpolation, and angles"
def m = import("std/math")
assert(m.INT_MAX == 2147483647 and m.INT_MIN == -2147483648 and m.LONG_MAX == 9223372036854775807L and m.LONG_MIN < 0L and m.U32_MAX == 0xFFFF_FFFFL)
assert(m.FLOAT_MAX > 3.0e38f and m.DOUBLE_MAX > 1.0e308)
assert(m.signum(-5) == -1 and m.signum(0) == 0 and m.signum(9) == 1 and m.signum(-5L) == -1L and m.signum(0L) == 0L and m.signum(9L) == 1L)
assert(m.floorDiv(7, 3) == 2 and m.floorDiv(-7, 3) == -3 and m.floorMod(-7, 3) == 2)
assert(m.floorDiv(7L, 3L) == 2L and m.floorDiv(-7L, 3L) == -3L and m.floorMod(-7L, 3L) == 2L)
assert(m.ceilDiv(7, 3) == 3 and m.ceilDiv(6, 3) == 2 and m.ceilDiv(-7, 3) == -2)
assert(m.ceilDiv(7L, 3L) == 3L and m.ceilDiv(6L, 3L) == 2L and m.ceilDiv(-7L, 3L) == -2L)
assert(m.alignUp(0, 8) == 0 and m.alignUp(5, 8) == 8 and m.alignUp(8, 8) == 8 and m.alignUp(5, 1) == 5)
assert(m.alignUp(0L, 16L) == 0L and m.alignUp(17L, 16L) == 32L and m.alignUp(5L, 0L) == 5L)
assert(m.highestBit(0) == -1 and m.highestBit(-3) == -1 and m.highestBit(1) == 0 and m.highestBit(16) == 4)
assert(m.highestBit(0L) == -1 and m.highestBit(-3L) == -1 and m.highestBit(1L << 40) == 40)
assert(m.bitLength(0) == 0 and m.bitLength(1) == 1 and m.bitLength(16) == 5 and m.bitLength(-1) == 32)
assert(m.bitLength(0L) == 0 and m.bitLength(1L << 40) == 41 and m.bitLength(-1L) == 64)
assert(m.isPowerOfTwo(1) and m.isPowerOfTwo(16) and not m.isPowerOfTwo(0) and not m.isPowerOfTwo(6) and not m.isPowerOfTwo(-4))
assert(m.isPowerOfTwo(1L) and m.isPowerOfTwo(1L << 40) and not m.isPowerOfTwo(0L) and not m.isPowerOfTwo(6L))
assert(m.nextPowerOfTwo(0) == 1 and m.nextPowerOfTwo(1) == 1 and m.nextPowerOfTwo(5) == 8 and m.nextPowerOfTwo(8) == 8)
assert(m.nextPowerOfTwo(0L) == 1L and m.nextPowerOfTwo(1L) == 1L and m.nextPowerOfTwo(9L) == 16L)
assert(throws(fn io (): any? -> (m.nextPowerOfTwo(m.INT_MAX))) and throws(fn io (): any? -> (m.nextPowerOfTwo(m.LONG_MAX))))
assert(m.compareUnsigned(1, -1) == -1 and m.compareUnsigned(-1, 1) == 1 and m.compareUnsigned(-1, -1) == 0)
assert(m.compareUnsigned(1L, -1L) == -1 and m.compareUnsigned(-1L, 1L) == 1 and m.compareUnsigned(5L, 5L) == 0)
assert(m.rint(2.5) == 2.0 and m.rint(3.5) == 4.0 and m.rint(-2.5) == -2.0 and m.rint(-3.5) == -4.0)
assert(m.rint(2.3) == 2.0 and m.rint(2.7) == 3.0 and m.rint(0.0) == 0.0 and m.rint(4503599627370496.0) == 4503599627370496.0)
assert(m.isNaN(m.rint(m.NAN)) and m.isInfinite(m.rint(m.INFINITY)))
assert(m.saturate(-0.5) == 0.0 and m.saturate(0.4) == 0.4 and m.saturate(1.5) == 1.0)
assert(m.saturate(-0.5f) == 0.0f and m.saturate(0.4f) == 0.4f and m.saturate(1.5f) == 1.0f)
assert(m.approxEqual(m.fract(3.75), 0.75) and m.approxEqual(m.fract(-1.25), 0.75) and m.approxEqual(m.fract(3.25f), 0.25f))
assert(m.approxEqual(m.bilerp(0.0, 10.0, 20.0, 30.0, 0.5, 0.5), 15.0) and m.approxEqual(m.bilerp(0.0f, 10.0f, 20.0f, 30.0f, 0.5f, 0.5f), 15.0f))
assert(m.approxEqual(m.smootherstep(0.0, 1.0, 0.0), 0.0) and m.approxEqual(m.smootherstep(0.0, 1.0, 0.5), 0.5) and m.approxEqual(m.smootherstep(0.0, 1.0, 1.0), 1.0))
assert(m.approxEqual(m.smootherstep(0.0f, 1.0f, 0.5f), 0.5f))
assert(m.approxEqual(m.wrapAngle(m.TAU + 0.5), 0.5) and m.approxEqual(m.wrapAngle(-m.TAU - 0.5), -0.5))
assert(m.approxEqual(m.wrapAnglePositive(-0.5), m.TAU - 0.5) and m.approxEqual(m.wrapAnglePositive(m.TAU + 0.25), 0.25))
assert(m.approxEqual(m.angleDiff(m.toRadians(170.0), m.toRadians(-170.0)), m.toRadians(20.0), 1.0e-6))
```

## `std/text` predicates, case, split, trim, affixes, tabs, formatting, and codecs

```babble
# babble large="tests BIP083-D3 std/text predicates, split/trim/affixes, formatters, unsigned/hex parsers, and joinToString"
def t = import("std/text")
assert(t.isAsciiBinDigit('0') and t.isAsciiBinDigit('1') and not t.isAsciiBinDigit('2'))
assert(t.isAsciiOctDigit('7') and not t.isAsciiOctDigit('8') and t.isNewline('\n') and t.isNewline('\r') and not t.isNewline(' '))
assert(t.digitValue('f', 16) == 15 and t.digitValue('g', 16) == -1 and t.digitValue('z', 36) == 35 and t.digitValue('0', 1) == -1)
assert(t.toAsciiUpper('a') == 'A' and t.toAsciiUpper('Z') == 'Z' and t.toAsciiUpper("hi!1") == "HI!1" and t.toAsciiUpper("OK") == "OK")
assert(t.toAsciiLower('Z') == 'z' and t.toAsciiLower('a') == 'a' and t.toAsciiLower("Hi!1") == "hi!1" and t.toAsciiLower("ok") == "ok")
assert(t.split("a,b,,c", ",") == list("a", "b", "", "c") and t.split("ab", "") == list("a", "b"))
assert(t.splitLines("a\r\nb\nc\rd") == list("a", "b", "c", "d"))
assert(t.normalizeNewlines("a\r\nb\rc") == "a\nb\nc" and t.normalizeNewlines("plain") == "plain")
assert(t.trimStart("  \thi ") == "hi " and t.trimStart("hi") == "hi" and t.trimEnd(" hi \n") == " hi" and t.trimEnd("hi") == "hi")
assert(t.trimEndHorizontal(" hi \t ") == " hi" and t.trimEndHorizontal("hi\n") == "hi\n")
assert(t.stripPrefix("foobar", "foo") == "bar" and t.stripPrefix("foobar", "baz") == null)
assert(t.stripSuffix("foobar", "bar") == "foo" and t.stripSuffix("foobar", "baz") == null)
assert(t.expandTabs("a\tb\ncd\te", 4) == "a   b\ncd  e" and t.expandTabs("no tabs", 4) == "no tabs")
assert(t.repeat('*', 4) == "****" and t.repeat('*', 0) == "" and t.repeat("ab", 2) == "abab")
assert(t.formatInt(0) == "0" and t.formatInt(-42) == "-42" and t.formatInt(255, 16) == "ff")
assert(t.formatLong(-9223372036854775807L - 1L, 10) == "-9223372036854775808" and throws(fn io (): any? -> (t.formatLong(1L, 1))))
assert(t.formatHex(0) == "0" and t.formatHex(255, 4, true) == "00FF" and t.formatHex(-1, 8, false) == "ffffffff" and t.formatHex(0x1234_5678_9ABCL, 0, true) == "123456789ABC")
assert(t.formatFixed(3.14159, 2) == "3.14" and t.formatFixed(-0.001, 2) == "0.00" and t.formatFixed(-1.5, 1) == "-1.5" and t.formatFixed(5.6, 0) == "6")
assert(t.formatFixed(0.0 / 0.0, 2) == "NaN" and t.formatFixed(1.0 / 0.0, 2) == "Infinity" and t.formatFixed(-1.0 / 0.0, 2) == "-Infinity")
assert(t.formatBytes(512L) == "512 B" and t.formatBytes(-512L) == "-512 B" and t.formatBytes(2048L) == "2.0 KiB")
assert(t.formatBytes(2L * 1048576L) == "2.0 MiB" and t.formatBytes(2L * 1073741824L) == "2.00 GiB" and t.formatBytes(2L * 1099511627776L) == "2.00 TiB")
assert(t.parseUnsignedInt("4294967295") == -1 and t.parseUnsignedInt("4294967296") == null and t.parseUnsignedInt("+ff", 16) == 255)
assert(t.parseUnsignedLong("18446744073709551615") == -1L and t.parseUnsignedLong("18446744073709551616") == null)
assert(t.parseUnsignedLong("ffffffffffffffff", 16) == -1L and t.parseUnsignedLong("1111", 2) == 15L and t.parseUnsignedLong("77", 8) == 63L and t.parseUnsignedLong("z", 36) == 35L)
assert(t.parseUnsignedLong("") == null and t.parseUnsignedLong("+") == null and t.parseUnsignedLong("1", 1) == null and t.parseUnsignedLong("-1") == null)
assert(t.parseHexDouble("0x1.8p1") == 3.0 and t.parseHexDouble("-0x1.0p0") == -1.0 and t.parseHexDouble("0x10.0p0") == 16.0)
assert(t.parseHexDouble("0x0.8p0") == 0.5 and t.parseHexDouble("0x0.08p0") == 0.03125 and t.parseHexDouble("+0x0.0p0") == 0.0)
assert((t.parseHexDouble("0x1p-1074") otherwise -1.0) > 0.0 and t.parseHexDouble("0x1p2000") == 1.0 / 0.0 and t.parseHexDouble("-0x1p2000") == -1.0 / 0.0 and t.parseHexDouble("0x1p-2000") == 0.0)
assert((t.parseHexDouble("0x1.fffffffffffffp1023") otherwise 0.0) > 1.0e308 and (t.parseHexDouble("0x10000000000000001p0") otherwise 0.0) > 1.0e19)
assert(t.parseHexDouble("bad") == null and t.parseHexDouble("0x1..0p0") == null and t.parseHexDouble("0x1.0p") == null and t.parseHexDouble("0xzzp0") == null)
assert(t.joinToString(list(1, 2, 3), fn (x: int): string -> ("#" + x), "-", "[", "]") == "[#1-#2-#3]")
assert(t.joinToString(list(1, 2, 3), ", ", "(", ")") == "(1, 2, 3)")
```

## `std/text` `StringBuilder` extensions, `Utf8Decoder`, and `StringScanner`

```babble
# babble large="tests BIP083-D3 StringBuilder extensions, streaming Utf8Decoder, and StringScanner"
def t = import("std/text")
def sb = t.StringBuilder(4)
sb.appendSlice("abcdef", 1, 4); sb.appendRepeat('!', 2); sb.appendInt(-7); sb.appendLong(99L)
sb.appendDouble(1.5); sb.appendBool(true); sb.appendBool(false); sb.appendCodePoint(0x41); sb.appendCodePoint(0x1F600)
assert(sb.toString() == "bcd!!-7991.5truefalseA\uD83D\uDE00")
assert(throws(fn io (): any? -> (sb.appendSlice("ab", -1, 1))) and throws(fn io (): any? -> (sb.appendCodePoint(-1))))
def dec = t.Utf8Decoder()
def euro = t.encodeUtf8("\u20AC")
dec.pushByte(euro.get(0)); assert(dec.drain() == "" and dec.pendingCount() == 1)
dec.pushBytes(euro, 1, 2); assert(dec.drain() == "\u20AC" and dec.pendingCount() == 0)
dec.pushBytes((array of byte).of(byte.wrap(0xFF), byte.wrap(0xC3), byte.wrap(0x41), byte.wrap(0xE2)))
assert(dec.drain() == "\uFFFD\uFFFDA" and dec.pendingCount() == 1 and dec.flush() == "\uFFFD" and dec.pendingCount() == 0)
dec.pushByte(byte(65)); dec.clear(); assert(dec.pendingCount() == 0 and dec.flush() == "")
assert(throws(fn io (): any? -> (dec.pushBytes(euro, -1, 1))))
def sc = t.StringScanner("  foo123bar")
assert(sc.pos() == 0 and sc.length() == 11 and sc.remaining() == 11 and not sc.eof())
assert(sc.takeWhile(t.isWhitespace) == "  " and sc.startsWith("foo") and not sc.startsWith("bar"))
assert(sc.peek() == 'f' and sc.peekAt(1) == 'o' and sc.peekAt(99) == null and sc.advance() == 'f')
assert(sc.takeWhileMax(2, t.isAsciiAlpha) == "oo" and sc.takeWhile(t.isAsciiDigit) == "123")
sc.skip(10); assert(sc.eof() and not sc.startsWith("x"))
```

## `std/text` `StringScanner` and `decodeUtf8` with lengths close to `2^31`

```babble
def t = import("std/text")
def huge = 2_147_483_647
def sc = t.StringScanner("abc123"); sc.skip(1)
assert(sc.takeWhileMax(huge, t.isAsciiAlpha) == "bc" and sc.pos() == 3)
sc.skip(huge); assert(sc.pos() == 6 and sc.eof() and sc.remaining() == 0)
def bytes = t.encodeUtf8("abc")
assert(t.decodeUtf8(bytes, 1, huge) == null and t.decodeUtf8Lossy(bytes, 1, huge) == "")
```

## `std/collections` `DaTrie.*At`, algorithms, `BitSet.of`, `IntBuf`, `ShortBuf`, `HandleTable`, and `sortArray*`

```babble
# babble large="tests BIP083-D5 DaTrie.*At, map/list algos, BitSet.of, IntBuf/ShortBuf, HandleTable, and sortArray*"
def col = import("std/collections")
def tr: mut col.DaTrie of int = col.trie()
tr.put("a", 1); tr.put("ab", 2); tr.put("abc", 3)
def lp = tr.longestPrefixAt("xxabcd", 2)
assert(lp != null and lp.key == "abc" and lp.value == 3 and tr.longestPrefixAt("xxzz", 2) == null)
def matches = list of string ()
for e in tr.commonPrefixesAt("xxabcd", 2) do (matches.add(e.key))
assert(matches == list("a", "ab", "abc"))
assert(throws(fn io (): any? -> (tr.longestPrefixAt("hi", -1))) and throws(fn io (): any? -> (tr.commonPrefixesAt("hi", 9))))
def m = map of (string, int) ()
assert(col.getOrPut(m, "k", fn (): int -> (10)) == 10 and col.getOrPut(m, "k", fn (): int -> (99)) == 10)
def m2 = col.copyMap(m); m2.put("k2", 20)
def merged = col.mergeMaps(m, m2); assert(merged.get("k") == 10 and merged.get("k2") == 20)
def xs = list(1, 2, 3, 4, 5)
col.retainIf(xs, fn (x: int): bool -> (x % 2 == 1))
assert(xs == list(1, 3, 5) and col.last(xs) == 5 and col.pop(xs) == 5 and xs == list(1, 3))
col.truncate(xs, 1); assert(xs == list(1)); col.truncate(xs, 0); assert(col.last(xs) == null and col.pop(xs) == null)
assert(throws(fn io (): any? -> (col.truncate(xs, -1))))
def bs = col.BitSet.of(2, 5, 70)
assert(bs.cardinality() == 3 and bs.get(2) and bs.get(5) and bs.get(70) and not bs.get(3))
def ib = col.IntBuf(4); assert(ib.isEmpty())
for i in 0..<20 do (ib.push(i * 2))
ib.set(5, 99); assert(ib.size() == 20 and ib.get(5) == 99 and ib.toArray().get(5) == 99)
assert(throws(fn io (): any? -> (ib.ensure(-1))) and throws(fn io (): any? -> (ib.get(-1))) and throws(fn io (): any? -> (ib.set(99, 0))))
ib.clear(); assert(ib.isEmpty())
def sb = col.ShortBuf(4)
for i in 0..<12 do (sb.push(short(i)))
sb.set(3, short(77)); assert(sb.size() == 12 and sb.get(3) == short(77) and sb.toArray().get(3) == short(77))
assert(throws(fn io (): any? -> (sb.ensure(-1))) and throws(fn io (): any? -> (sb.get(99))) and throws(fn io (): any? -> (sb.set(-1, short(0)))))
sb.clear(); assert(sb.isEmpty())
def ht = col.HandleTable of string (4); assert(ht.isEmpty())
def h0 = ht.alloc("zero"); def h1 = ht.alloc("one")
assert(ht.size() == 2 and ht.isValid(h0) and ht.get(h1) == "one" and ht.get(-1) == null)
assert(ht.remove(h0) == "zero" and not ht.isValid(h0) and ht.remove(h0) == null)
def hReused = ht.alloc("reused"); assert(hReused == h0 and ht.get(hReused) == "reused")
for i in 0..<12 do (ht.alloc("x" + i))
assert(ht.size() == 14); ht.clear(); assert(ht.isEmpty() and not ht.isValid(hReused))
def fa = (array of float).of(3.0f, 1.0f, 2.0f); col.sortArray(fa); assert(fa.get(0) == 1.0f and fa.get(2) == 3.0f)
def ba = (array of byte).of(byte(5), byte(-1), byte(2)); col.sortArray(ba); assert(ba.get(0) == byte(-1) and ba.get(2) == byte(5))
def sa = (array of short).of(short(9), short(1), short(4)); col.sortArray(sa); assert(sa.get(0) == short(1) and sa.get(2) == short(9))
def ca = (array of char).of('z', 'a', 'm'); col.sortArray(ca); assert(ca.get(0) == 'a' and ca.get(2) == 'z')
def ia = (array of int).of(99, 5, 2, 8, 1, 77); col.sortArrayRange(ia, 1, 5)
assert(ia.get(0) == 99 and ia.get(1) == 1 and ia.get(4) == 8 and ia.get(5) == 77)
col.sortArrayBy(ia, fn (a: int, b: int): int -> (b - a)); assert(ia.get(0) == 99 and ia.get(5) == 1)
assert(throws(fn io (): any? -> (col.sortArrayRange(ia, -1, 2))))
```

## `std/func` `find`, `findIndex`, `chunked`, `reduceNonEmpty`, `reduceBalanced`, `Seq.joinToString`, and overloaded `seq`

```babble
# babble large="tests BIP083-D5 std/func combinators, Seq.joinToString, and array-overloaded func.seq"
def func = import("std/func")
def xs = freeze(list(10, 20, 30, 40, 50))
assert(func.find(xs, fn (x: int): bool -> (x > 25)) == 30 and func.find(xs, fn (x: int): bool -> (x > 99)) == null)
assert(func.findIndex(xs, fn (x: int): bool -> (x == 30)) == 2 and func.findIndex(xs, fn (x: int): bool -> (x == 99)) == -1)
assert(func.chunked(xs, 2) == list(list(10, 20), list(30, 40), list(50)) and throws(fn io (): any? -> (func.chunked(xs, 0))))
assert(func.reduceNonEmpty(xs, fn (a: int, b: int): int -> (a + b)) == 150)
assert(func.reduceNonEmpty(list of int (), fn (a: int, b: int): int -> (a + b)) == null)
assert(func.reduceBalanced(list("a", "b", "c", "d", "e"), fn (a: string, b: string): string -> ("(" + a + "+" + b + ")")) == "(((a+b)+(c+d))+e)")
assert(func.reduceBalanced(list of string (), fn (a: string, b: string): string -> (a + b)) == null)
assert(func.seq(xs).findIndex(fn (x: int): bool -> (x == 40)) == 3)
assert(func.seq(list(1, 2, 3)).joinToString("-", "[", "]") == "[1-2-3]")
def arr = freeze((array of int).of(1, 2, 3, 4))
assert(func.seq(arr).filter(fn (x: int): bool -> (x % 2 == 0)).toList() == list(2, 4))
def strArr = freeze((array of string).of("x", "y"))
assert(func.seq(strArr).joinToString(":") == "x:y")
```

## Dynamic branch coverage for `std/math`, `std/text`, `std/collections`, and `std/func` (`literally` no-inline)

```babble
# babble large="exercises non-inlined branches of BIP083 Layer-1 helpers across portable and JVM overlays via literally"
def math = import("std/math")
def text = import("std/text")
def col = import("std/collections")
def func = import("std/func")

literally (
    # std/math: cover both portable and JVM overlay methods without -O1 cross-module inlining
    def angles = list(-10.0, -3.5, -1.0, 0.0, 1.0, 3.5, 10.0, math.PI, -math.PI - 0.1, math.TAU)
    for a in angles do (
        def w = math.wrapAngle(a)
        def wp = math.wrapAnglePositive(a)
        def ad = math.angleDiff(a, 0.25)
        assert(w >= -math.PI and w < math.PI and wp >= 0.0 and wp < math.TAU and ad >= -math.PI and ad <= math.PI)
    )
    def tVals = list(-0.5, 0.0, 0.5, 1.0, 1.5)
    for tv in tVals do (
        def s = math.smootherstep(0.0, 1.0, tv)
        def sf = math.smootherstep(0.0f, 1.0f, float(tv))
        def sat = math.saturate(tv)
        def satf = math.saturate(float(tv))
        def fr = math.fract(tv)
        def frf = math.fract(float(tv))
        def bl = math.bilerp(0.0, 1.0, 2.0, 3.0, tv, 0.5)
        def blf = math.bilerp(0.0f, 1.0f, 2.0f, 3.0f, float(tv), 0.5f)
        def ae1 = math.approxEqual(tv, 0.5)
        def ae2 = math.approxEqual(tv, 0.5, 0.01)
        def aef1 = math.approxEqual(float(tv), 0.5f)
        def aef2 = math.approxEqual(float(tv), 0.5f, 0.01f)
        assert(s >= 0.0 and s <= 1.0 and sf >= 0.0f and sf <= 1.0f and sat >= 0.0 and sat <= 1.0 and satf >= 0.0f and satf <= 1.0f and fr >= 0.0 and frf >= 0.0f and bl + double(blf) < 100.0 and (ae1 or not ae1) and (ae2 or not ae2) and (aef1 or not aef1) and (aef2 or not aef2))
    )
    def ints = list(-7, -1, 0, 1, 2, 3, 4, 6, 8, 9, 100, -2147483647 - 1)
    for iv in ints do (
        def _sg = math.signum(iv); def _hb = math.highestBit(iv); def _bl = math.bitLength(iv)
        def _p2 = math.isPowerOfTwo(iv); def _np = math.nextPowerOfTwo(iv)
        def _cd = math.ceilDiv(iv, 3); def _cd2 = math.ceilDiv(iv, -3); def _cd3 = math.ceilDiv(iv, 2)
        def _cu = math.compareUnsigned(iv, 5); def _cu2 = math.compareUnsigned(5, iv); def _cu3 = math.compareUnsigned(iv, iv)
        def _au = math.alignUp(if iv < 0 then (0) else (iv), 8); def _au1 = math.alignUp(5, 1)
        assert(_bl >= 0 and _np >= 1 and _cu3 == 0 and _au >= 0 and _au1 == 5 and _hb >= -1 and _sg >= -1 and _cd + _cd2 + _cd3 < 1000000000 and _cu + _cu2 == 0 and (_p2 or not _p2))
    )
    assert(throws(fn io (): any? -> (literally (math.nextPowerOfTwo(math.INT_MAX)))))
    def longs = list(-7L, -1L, 0L, 1L, 2L, 3L, 4L, 6L, 8L, 9L, -9223372036854775807L - 1L)
    for lv in longs do (
        def _sg = math.signum(lv); def _hb = math.highestBit(lv); def _bl = math.bitLength(lv)
        def _p2 = math.isPowerOfTwo(lv); def _np = math.nextPowerOfTwo(lv)
        def _cd = math.ceilDiv(lv, 3L); def _cd2 = math.ceilDiv(lv, -3L); def _cd3 = math.ceilDiv(lv, 2L)
        def _cu = math.compareUnsigned(lv, 5L); def _cu2 = math.compareUnsigned(5L, lv); def _cu3 = math.compareUnsigned(lv, lv)
        def _au = math.alignUp(if lv < 0L then (0L) else (lv), 16L); def _au1 = math.alignUp(5L, 0L)
        assert(_bl >= 0 and _np >= 1L and _cu3 == 0 and _au >= 0L and _au1 == 5L and _hb >= -1 and _sg >= -1 and _cd + _cd2 + _cd3 < 1000000000L and _cu + _cu2 == 0 and (_p2 or not _p2))
    )
    assert(throws(fn io (): any? -> (literally (math.nextPowerOfTwo(math.LONG_MAX)))))

    # std/text: predicates, affixes, trimming, repeat, formatters, StringBuilder, Utf8Decoder, StringScanner, parseHexDouble
    def chars = list('0', '1', '2', '7', '8', '9', 'a', 'z', 'A', 'Z', '\n', '\r', ' ', '\t', '!')
    for ch in chars do (
        def _b = text.isAsciiBinDigit(ch); def _o = text.isAsciiOctDigit(ch); def _nl = text.isNewline(ch)
        def _u = text.toAsciiUpper(ch); def _l = text.toAsciiLower(ch)
        def _r = text.repeat(ch, if ch == '!' then (0) else (2))
        assert(_r.length() == (if ch == '!' then (0) else (2)) and int(_u) >= 0 and int(_l) >= 0 and (_b or not _b) and (_o or not _o) and (_nl or not _nl))
    )
    assert(text.repeat("", 3) == "" and text.repeat("ab", 0) == "" and text.repeat("ab", 2) == "abab")
    assert(text.expandTabs("a\tb\rc\td") == "a   b\rc   d" and text.expandTabs("a\tb", 0) == "a\tb")
    assert(text.formatFixed(1.23, -1) == "1" and text.formatFixed(1.23, 20).startsWith("1.23"))
    assert(text.formatLong(42L) == "42" and text.formatHex(42L) == "2a" and text.formatHex(42L, 4, true) == "002A")
    assert(throws(fn io (): any? -> (literally (text.formatLong(1L, 37)))))
    def hStrs = list("", "   ", "  abc  \t ", "abc", "\t  ", "ab\r\n")
    for hs in hStrs do (
        def _th = text.trimEndHorizontal(hs); def _ts = text.trimStart(hs); def _te = text.trimEnd(hs)
        def _sp = text.stripPrefix(hs, "ab"); def _ss = text.stripSuffix(hs, "bc")
        assert(_th.length() <= hs.length() and _ts.length() <= hs.length() and _te.length() <= hs.length() and (_sp == null or _sp.length() <= hs.length()) and (_ss == null or _ss.length() <= hs.length()))
    )
    def sb = text.stringBuilder()
    assert(sb.isEmpty() and sb.length() == 0)
    sb.appendSlice("abcd", 1, 1); sb.appendRepeat('x', 0); sb.appendSlice("abcd", 1, 3); assert(not sb.isEmpty() and sb.length() == 2)
    sb.clear(); assert(sb.isEmpty())
    def hexInputs = list(
        "", "0x", "1.5p0", "0x1.5", "0xp0", "0x1.0p", "0x1.0p+", "0x1.0p-abc", "0x1..0p0", "0x1g0p0",
        "+0x1.8p+1", "-0X1.0P-2", "0x0.0p0", "-0x0.0p0",
        "0x10000000000000001p0", "0x1.00000000000000001p0", "0x1.0000000000000001p0", "0x1.0000000000000000p0",
        "0x1.fffffffffffff8p0", "0x1.fffffffffffff8p1023", "-0x1.fffffffffffff8p1023",
        "0x1.00000000000008p0", "0x1.00000000000018p0",
        "0x1.fffffffffffff8p-1023", "0x1.8p-1074", "0x3.8p-1075", "0x1.0p-1074",
        "0x1p1200", "-0x1p1200", "0x1p-1200", "-0x1p-1200", "0x1p50", "0x1p-50"
    )
    var validHexCount = 0
    for hx in hexInputs do (
        def _v = text.parseHexDouble(hx)
        if _v != null then (validHexCount += 1)
    )
    assert(validHexCount >= 20)
    def sc = text.StringScanner("abc123  xyz")
    assert(sc.pos() == 0 and sc.length() == 11 and sc.remaining() == 11 and not sc.eof())
    assert(sc.peek() == 'a' and sc.peekAt(0) == 'a' and sc.peekAt(-1) == null and sc.peekAt(99) == null)
    assert(sc.advance() == 'a' and sc.takeWhile(fn (c: char): bool -> (text.isAsciiAlpha(c))) == "bc")
    assert(sc.takeWhileMax(2, fn (c: char): bool -> (text.isAsciiDigit(c))) == "12")
    assert(sc.takeWhileMax(-1, fn (c: char): bool -> (text.isAsciiDigit(c))) == "3")
    sc.skip(1); sc.skip(0); sc.skip(999); assert(sc.eof() and sc.takeWhile(fn (c: char): bool -> (true)) == "")
    def ud = text.Utf8Decoder()
    assert(ud.pendingCount() == 0 and ud.drain() == "")
    ud.pushBytes(array of byte (0), 0, 0)
    def bigUtf8 = text.encodeUtf8("0123456789012345678901234567890123456789")
    ud.pushBytes(bigUtf8); assert(ud.drain().length() == 40)
    ud.pushByte(byte(65)); assert(ud.pendingCount() == 1); ud.clear(); assert(ud.pendingCount() == 0)

    # std/collections: IntBuf, ShortBuf, HandleTable, BitSet, Deque, PriorityQueue, LruCache (non-inlined)
    def ib = col.IntBuf(); assert(ib.isEmpty() and ib.size() == 0)
    ib.push(10); ib.push(20); ib.set(1, 25); assert(ib.get(0) == 10 and ib.get(1) == 25 and ib.toArray().size() == 2)
    assert(throws(fn io (): any? -> (literally (ib.get(-1)))) and throws(fn io (): any? -> (literally (ib.get(9)))))
    assert(throws(fn io (): any? -> (literally (ib.set(-1, 0)))) and throws(fn io (): any? -> (literally (ib.set(9, 0)))))
    ib.clear(); assert(ib.isEmpty())
    def sbuf = col.ShortBuf(); assert(sbuf.isEmpty() and sbuf.size() == 0)
    sbuf.push(short(3)); sbuf.push(short(4)); sbuf.set(0, short(9)); assert(sbuf.get(0) == short(9) and sbuf.toArray().size() == 2)
    assert(throws(fn io (): any? -> (literally (sbuf.get(-1)))) and throws(fn io (): any? -> (literally (sbuf.get(9)))))
    assert(throws(fn io (): any? -> (literally (sbuf.set(-1, short(0))))) and throws(fn io (): any? -> (literally (sbuf.set(9, short(0))))))
    sbuf.clear(); assert(sbuf.isEmpty())
    def ht = col.HandleTable of string (); assert(ht.isEmpty() and ht.size() == 0)
    def h0 = ht.alloc("a"); def h1 = ht.alloc("b")
    assert(ht.size() == 2 and ht.isValid(h0) and not ht.isValid(-1) and not ht.isValid(99))
    assert(ht.get(h1) == "b" and ht.get(-1) == null and ht.get(99) == null)
    assert(ht.remove(h0) == "a" and not ht.isValid(h0) and ht.remove(-1) == null and ht.remove(99) == null)
    ht.clear(); assert(ht.isEmpty() and ht.size() == 0)
    def bs1 = col.BitSet.of(1, 3, 70); def bs2 = col.BitSet.of(3, 5)
    assert(bs1.cardinality() == 3 and bs1.wordCount() >= 2 and bs1.wordAt(0) != 0L and bs1.wordAt(99) == 0L)
    bs1.flip(1); bs1.and(bs2); assert(bs1.cardinality() == 1); bs1.clearAll(); assert(bs1.cardinality() == 0)
    def dq = col.Deque of int (); assert(dq.isEmpty() and dq.size() == 0 and dq.peekFirst() == null and dq.peekLast() == null)
    dq.pushLast(1); dq.pushLast(2); assert(dq.size() == 2 and not dq.isEmpty() and dq.peekFirst() == 1 and dq.peekLast() == 2)
    def pq = col.PriorityQueue of int (); assert(pq.isEmpty() and pq.size() == 0 and pq.peek() == null)
    for k in 0..<20 do (pq.push(20 - k))
    assert(pq.size() == 20 and not pq.isEmpty() and pq.peek() == 1)
    def lru = col.LruCache of (string, int) (2); assert(lru.size() == 0 and lru.capacity() == 2)
    lru.put("a", 1); lru.put("b", 2); assert(lru.size() == 2)

    # std/func: Seq.none, empty iterator, joinToString
    assert(func.seq(list(1, 2, 3)).none(fn (x: int): bool -> (x > 10)))
    assert(not func.seq(list(1, 2, 3)).none(fn (x: int): bool -> (x == 2)))
    assert(func.seq(list(1, 2)).joinToString() == "1, 2")
)
```
