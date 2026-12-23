# Layer 1 `std/hash` (`BIP083-D2`)

```babble
# babble preamble
def hash = import("std/hash")
def text = import("std/text")
```

```skip
interpreter-lean: stuck: No such name: import; unsupported: 'array'; unsupported: 'byte'
```

## Official XXH64 test vectors (empty, short, medium, and multi-stripe)

```babble
# babble large="verifies official XXH64 reference vectors across tail and stripe regimes"
assert(hash.xxh64(array of byte (0)) == 0xEF46_DB37_51D8_E999L)
assert(hash.xxh64(array of byte (0), 0, -1, 0x9E37_79B1L) == 0xAC75_FDA2_929B_17EFL)
assert(hash.xxh64(text.encodeUtf8("a")) == 0xD24E_C4F1_A98C_6E5BL)
assert(hash.xxh64(text.encodeUtf8("abc")) == 0x44BC_2CF5_AD77_0999L)
assert(hash.xxh64(text.encodeUtf8("abcd")) == 0xDE03_27B0_D25D_92CCL)
def eight = text.encodeUtf8("01234567")
def s8 = hash.Xxh64(0L); s8.update(eight); assert(hash.xxh64(eight) == s8.digest())
def thirtyTwo = text.encodeUtf8("0123456789abcdef0123456789abcdef")
def s32 = hash.Xxh64(0L); s32.update(thirtyTwo); assert(hash.xxh64(thirtyTwo) == s32.digest())
assert(hash.xxh64Low32(text.encodeUtf8("abc")) == int.wrap(0x44BC_2CF5_AD77_0999L))
assert(hash.xxh64(text.encodeUtf8("abc"), 0, -1, 42L) != hash.xxh64(text.encodeUtf8("abc")))
```

## Streaming `Xxh64` matches one-shot `xxh64` across arbitrary chunk boundaries

```babble
# babble large="tests streaming Xxh64 across chunk boundaries and reset with default/new seed"
def data = array of byte (100)
for i in 0..<100 do (data.at(i) = byte.wrap(i * 37 + 13))
def oneshot = hash.xxh64(data, 0, 100, 12345L)
def s = hash.Xxh64(12345L)
s.update(data, 0, 0); s.update(data, 0, 7); s.update(data, 7, 11); s.update(data, 18, 25); s.update(data, 43, 57)
assert(s.digest() == oneshot and s.digestLow32() == hash.xxh64Low32(data, 0, 100, 12345L))
s.reset(); s.update(data, 0, 10)
assert(s.digest() == hash.xxh64(data, 0, 10, 12345L))
s.reset(0L)
assert(s.digest() == hash.xxh64(array of byte (0)))
def sDef = hash.Xxh64()
assert(sDef.digest() == hash.xxh64(array of byte (0)))
```
