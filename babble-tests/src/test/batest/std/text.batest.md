# Layer 1 `std/text` (`BIP051-D1`)

```skip
interpreter-lean: unsupported: char literal; stuck: No such name: import; unsupported: 'array'; unsupported: float literal
```

## `StringBuilder` append, clear, and toString

```babble
def text = import("std/text")
def sb = text.stringBuilder()
sb.append("hello")
sb.appendChar(' ')
sb.appendLine("world")
assert(sb.length() == 12 and not sb.isEmpty())
assert(sb.toString() == "hello world\n")
sb.clear()
assert(sb.isEmpty() and sb.toString() == "")
```

## UTF-8 encode, decode, and caller-buffer `encodeUtf8Into`

```babble
def text = import("std/text")
def s = "A\u00e9\u20ac"
def bytes = text.encodeUtf8(s)
assert(bytes.size() == 6 and text.utf8Length(s) == 6)
assert(text.decodeUtf8(bytes) == s)
def dst = array of byte(10)
def written = text.encodeUtf8Into("hi!", dst, 2)
assert(written == 3 and text.decodeUtf8(dst, 2, 3) == "hi!")
```

## UTF-8 malformed rejection and lossy decode

```babble
def text = import("std/text")
def bad = array of byte(2)
bad.set(0, byte(-1))
bad.set(1, byte(65))
assert(text.decodeUtf8(bad) == null)
assert(text.decodeUtf8Lossy(bad) == "\ufffdA")
```

## Safe `nothrow` integer parsing

```babble
def text = import("std/text")
assert(text.parseInt("42") == 42 and text.parseInt("-2147483648") == -2147483648)
assert(text.parseInt("ff", 16) == 255 and text.parseInt("nope") == null)
assert(text.parseInt("9999999999") == null)
assert(text.parseLong("9223372036854775807") == 9223372036854775807L)
assert(text.parseLong("-9223372036854775808") == (-9223372036854775807L - 1L))
```

## Safe `nothrow` float, double, and bool parsing

```babble
def text = import("std/text")
assert(text.parseDouble("3.5") == 3.5 and text.parseDouble("bad") == null)
assert(text.parseFloat("1.5") == 1.5f and text.parseFloat("") == null)
assert(text.parseBool("true") == true and text.parseBool("false") == false)
assert(text.parseBool("yes") == null)
```

## `join`, `repeat`, `padLeft`, `padRight`, and `formatIntInto`

```babble
def text = import("std/text")
assert(text.join(list("a", "b", "c"), ", ") == "a, b, c")
assert(text.repeat("ab", 3) == "ababab" and text.repeat("ab", 0) == "")
assert(text.padLeft("7", 3, '0') == "007" and text.padRight("hi", 5, '.') == "hi...")
def buf = array of byte(16)
def n = text.formatIntInto(-255, buf, 0, 16)
assert(text.decodeUtf8(buf, 0, n) == "-ff")
```

## ASCII predicates

```babble
def text = import("std/text")
assert(text.isAsciiDigit('5') and not text.isAsciiDigit('a'))
assert(text.isAsciiAlpha('Z') and text.isAsciiAlnum('9'))
assert(text.isAsciiHexDigit('f') and not text.isAsciiHexDigit('g'))
assert(text.isWhitespace('\t') and not text.isWhitespace('x'))
```

## Hex codec

```babble
def text = import("std/text")
def raw = text.encodeUtf8("Man")
assert(text.encodeHex(raw) == "4d616e")
def unhex = text.decodeHex("4D616e")
assert(unhex != null and text.decodeUtf8(unhex) == "Man")
assert(text.decodeHex("abc") == null and text.decodeHex("zz") == null)
```

## Base64 codec

```babble
def text = import("std/text")
assert(text.encodeBase64(text.encodeUtf8("Man")) == "TWFu")
assert(text.encodeBase64(text.encodeUtf8("Ma")) == "TWE=")
def unb64 = text.decodeBase64("TWE=")
assert(unb64 != null and text.decodeUtf8(unb64) == "Ma")
assert(text.decodeBase64("!!!") == null)
```

## StringBuilder lifecycle and text edge branches

```babble
def text = import("std/text")
def sb = text.stringBuilder(32)
assert(sb.isEmpty() and sb.length() == 0)
sb.append("hi")
assert(not sb.isEmpty() and sb.length() == 2)
sb.clear()
assert(sb.isEmpty() and sb.toString() == "")
assert(text.join(list of string(), ",") == "")
assert(text.padLeft("abcd", 2, '0') == "abcd" and text.padRight("abcd", 2, '0') == "abcd")
```

## Lossy decode, trimmed float parse, and empty codec inputs

```babble
def text = import("std/text")
def bad = array of byte(1)
bad.set(0, byte(-1))
assert(text.decodeUtf8Lossy(bad) == "\uFFFD")
assert(text.parseDouble(" 2.5 ") == 2.5 and text.parseFloat(" 1.25 ") == 1.25f)
assert(text.encodeHex(array of byte(0)) == "" and text.encodeBase64(array of byte(0)) == "")
```
