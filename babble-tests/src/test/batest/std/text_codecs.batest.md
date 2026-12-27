# Standard Library: `std/text` Classifiers, UTF-8, Parsing, and Codecs (`BIP051-I2`)

Covers boundary branches across `StringBuilder`, ASCII/whitespace classifiers, UTF-8 surrogate/malformed encoding & decoding, integer/boolean parsing, `formatIntInto`, hex, and Base64 codecs.

```babble
# babble preamble
def t = import("std/text")
def b = fn (v: int): byte -> (byte((v << 24) >> 24))
def bs = fn (xs: list of int): array of byte -> (
    def a = array of byte (xs.size())
    var i: int = 0
    while i < xs.size() do (a.set(i, b(xs.get(i))); i += 1)
    a
)
def countMatch = fn (s: string, p: fn (char): bool): int -> (
    var n: int = 0
    var i: int = 0
    while i < s.length() do (if p(s.charAt(i)) then (n += 1); i += 1)
    n
)
```

```skip
interpreter-lean: unsupported: type byte
```

## `StringBuilder` capacity growth, empty appends, and default arguments

```babble
def sb = t.stringBuilder(0)
assert(sb.isEmpty())
sb.append("")
sb.append("012345678901234567890123456789012345")
sb.appendLine()
assert(sb.length() == 37)
def sb2 = t.stringBuilder()
sb2.appendLine("ok")
assert(sb2.toString() == "ok\n")
```

## ASCII digit, case, alpha, alnum, hex, and whitespace classifiers

```babble
assert(countMatch("/09:", t.isAsciiDigit) == 2)
assert(countMatch("`az{", t.isAsciiLower) == 2)
assert(countMatch("@AZ[", t.isAsciiUpper) == 2)
assert(countMatch("aZ0!@`[{", t.isAsciiAlpha) == 2)
assert(countMatch("09aZ!/:@`[{", t.isAsciiAlnum) == 4)
assert(countMatch("09afAFgG/:@`", t.isAsciiHexDigit) == 6)
assert(countMatch(" \t\n\r\fx!", t.isWhitespace) == 5)
```

## UTF-8 4-byte astral surrogate pairs and lone surrogate handling

```babble
def em = "\ud83d\ude00"
assert(t.utf8Length(em) == 4 and t.decodeUtf8(t.encodeUtf8(em))! == em)
assert(t.utf8Length("\ud83da") == 4 and t.utf8Length("\ud83d") == 3 and t.utf8Length("\udc00") == 3)
assert(t.decodeUtf8(t.encodeUtf8("\ud83da"))! == "\ufffda")
assert(t.decodeUtf8(t.encodeUtf8("\ud83d"))! == "\ufffd" and t.decodeUtf8(t.encodeUtf8("\udc00"))! == "\ufffd")
```

## UTF-8 decode bounds checks and truncated/invalid 2-byte sequences

```babble
def ok = t.encodeUtf8("ab")
assert(t.decodeUtf8(ok, -1, 1) == null and t.decodeUtf8(ok, 1, 5) == null and t.decodeUtf8(ok, 0, -2)! == "ab")
assert(t.decodeUtf8Lossy(ok, -1, 1) == "" and t.decodeUtf8Lossy(ok, 0, 1) == "a")
def t2 = bs(list(195))
def o2 = bs(list(192, 175))
assert(t.decodeUtf8(t2) == null and t.decodeUtf8Lossy(t2) == "\ufffd" and t.decodeUtf8(o2) == null)
```

## UTF-8 truncated and invalid 3-byte and 4-byte sequences

```babble
assert(t.decodeUtf8(bs(list(195, 32))) == null and t.decodeUtf8(bs(list(226, 130))) == null)
assert(t.decodeUtf8Lossy(bs(list(226, 130))) == "\ufffd\ufffd" and t.decodeUtf8(bs(list(237, 160, 128))) == null)
assert(t.decodeUtf8(bs(list(240, 159, 152))) == null and t.decodeUtf8(bs(list(240, 128, 128, 128))) == null)
assert(t.decodeUtf8(bs(list(244, 144, 128, 128))) == null)
```

## UTF-8 lossy recovery for invalid multi-byte sequences

```babble
assert(t.decodeUtf8Lossy(bs(list(192, 175))) == "\ufffd\ufffd")
assert(t.decodeUtf8Lossy(bs(list(237, 160, 128))).length() > 0)
assert(t.decodeUtf8Lossy(bs(list(240, 159, 152))).length() > 0)
assert(t.decodeUtf8Lossy(bs(list(244, 144, 128, 128))).length() > 0)
```

## `parseInt` and `parseLong` radix, sign, and overflow edge cases

```babble
assert(t.parseLong("42", 1) == null and t.parseLong("42", 37) == null and t.parseLong("") == null)
assert(t.parseLong("+") == null and t.parseLong("-") == null and t.parseLong("+42")! == 42L and t.parseLong("8", 8) == null)
assert(t.parseLong("99999999999999999999") == null and t.parseLong("9223372036854775808") == null)
```

## `parseInt` overflow, `parseFloat`, `parseDouble`, and `parseBool`

```babble
def parseB = fn (s: string): bool? -> (t.parseBool(s))
assert(t.parseInt("-2147483649") == null and t.parseInt("2147483648") == null)
assert(t.parseDouble("   ") == null and t.parseFloat("") == null)
assert(parseB("true")! and not parseB("false")! and parseB("yes") == null)
```

## `repeat`, `padLeft`, `padRight` edge cases

```babble
assert(t.repeat("x", 0) == "" and t.repeat("", 3) == "")
assert(t.padLeft("abc", 2) == "abc" and t.padLeft("a", 3) == "  a")
assert(t.padRight("abc", 2) == "abc" and t.padRight("a", 3) == "a  ")
```

## `formatIntInto` zero, negative, offset, and invalid radix

```babble
def dst = array of byte (16)
assert(t.formatIntInto(0, dst) == 1 and dst.get(0) == b(48))
assert(t.formatIntInto(-42, dst, 2, 10) == 3 and t.decodeUtf8(dst, 2, 3)! == "-42")
var bad = false
try (t.formatIntInto(1, dst, 0, 1)) catch _ (bad = true)
assert(bad)
```

## Hex invalid digits and Base64 padding variants

```babble
assert(t.decodeHex("z0") == null and t.decodeHex("0z") == null and t.decodeHex("!0") == null and t.decodeHex("0!") == null)
assert(t.encodeBase64(array of byte (0)) == "" and t.decodeBase64("")!.size() == 0)
assert(t.encodeBase64(t.encodeUtf8("a")) == "YQ==" and t.encodeBase64(t.encodeUtf8("ab")) == "YWI=" and t.encodeBase64(t.encodeUtf8("abc")) == "YWJj")
```

## Base64 round-trips, full alphabet, and malformed input rejection

```babble
assert(t.decodeUtf8(t.decodeBase64("YQ==")!)! == "a" and t.decodeUtf8(t.decodeBase64("YWI=")!)! == "ab" and t.decodeUtf8(t.decodeBase64("YWJj")!)! == "abc")
def all = t.decodeBase64("09AZaz+/")!
assert(all.size() == 6 and t.encodeBase64(all) == "09AZaz+/")
assert(t.decodeBase64("YQ=A") == null and t.decodeBase64("YQ==AAAA") == null and t.decodeBase64("YWI=AAAA") == null)
```

## Base64 invalid character positions

```babble
assert(t.decodeBase64("{AAA") == null and t.decodeBase64("A:AA") == null and t.decodeBase64("AA@A") == null and t.decodeBase64("AAA!") == null)
```

## `parseBool` via HOF, `formatIntInto` high radix, and 3/4-byte bad UTF-8

```babble
def runB = fn (f: fn (string): bool?, s: string): bool? -> (f(s))
assert(runB(t.parseBool, "true")! and not runB(t.parseBool, "false")! and runB(t.parseBool, "x") == null)
var badR = false
try (t.formatIntInto(1, array of byte (8), 0, 37)) catch _ (badR = true)
assert(badR and t.parseLong("!", 10) == null and t.decodeUtf8(bs(list(226, 128, 0))) == null)
```

## Overlong and out-of-range 3-byte and 4-byte UTF-8 sequences

```babble
assert(t.decodeUtf8(bs(list(224, 128, 128))) == null and t.decodeUtf8(bs(list(240, 144, 128, 0))) == null)
assert(t.decodeUtf8(bs(list(240, 128, 128, 128))) == null and t.decodeUtf8(bs(list(244, 144, 128, 128))) == null)
def buf = array of byte (8)
assert(t.encodeUtf8Into("hi", buf, 2) == 2 and t.decodeUtf8(buf, 2, -1)!.length() == 6)
```

## Base64URL unpadded and padded encoding

```babble
assert(t.encodeBase64Url(array of byte (0)) == "" and t.decodeBase64Url("")!.size() == 0)
assert(t.encodeBase64Url(t.encodeUtf8("a")) == "YQ" and t.encodeBase64Url(t.encodeUtf8("a"), true) == "YQ==")
assert(t.encodeBase64Url(t.encodeUtf8("ab")) == "YWI" and t.encodeBase64Url(t.encodeUtf8("abc")) == "YWJj")
assert(t.encodeBase64Url(t.encodeUtf8("abc"), true) == "YWJj")
```

## Base64URL decoding and full URL-safe alphabet

```babble
assert(t.decodeUtf8(t.decodeBase64Url("YQ")!)! == "a" and t.decodeUtf8(t.decodeBase64Url("YQ==")!)! == "a")
assert(t.decodeUtf8(t.decodeBase64Url("YWI")!)! == "ab" and t.decodeUtf8(t.decodeBase64Url("YWI=")!)! == "ab")
def urlAll = t.decodeBase64Url("09AZaz-_")!
assert(urlAll.size() == 6 and t.encodeBase64Url(urlAll) == "09AZaz-_")
```

## Base64URL malformed input rejection

```babble
def bad = fn (s: string): bool -> (t.decodeBase64Url(s) == null)
assert(bad("a") and bad("abcde") and bad("09AZaz+/") and bad("YQ="))
assert(bad("Y!") and bad("!Y") and bad("YW!") and bad("!YW") and bad("Y!W"))
assert(bad("!AAA") and bad("A:AA") and bad("AA^A") and bad("AAA~"))
```
