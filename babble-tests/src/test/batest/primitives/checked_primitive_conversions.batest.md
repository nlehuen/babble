# Checked primitive conversions, precision cliffs, and bounds promotion

References: `BIP064` (`Convert` / `ProvenConvert`, `ConvertFunction.check*`, `WasmConvEmitter`, `builtins.ba`).

```babble
;; babble preamble
def fails = fn (f: fn (): any?): bool -> (
    try (f(); false) catch: exception then (true)
)
def nanF: float = float(0.0 / 0.0)
def infF: float = float(1.0 / 0.0)
def nanD: double = 0.0 / 0.0
def infD: double = 1.0 / 0.0
```

```skip
interpreter-lean: unsupported: type float; unsupported: char literal; unsupported: float literal
```

## Short and int to byte boundaries and range failures

```babble
def s2b = fn (x: short): byte -> (byte(x))
def i2b = fn (x: int): byte -> (byte(x))
assert(s2b(short(-128)) == -128 and s2b(short(127)) == 127)
assert(fails(fn () -> (s2b(short(-129)))) and fails(fn () -> (s2b(short(128)))))
assert(i2b(-128) == -128 and i2b(127) == 127)
assert(fails(fn () -> (i2b(-129))) and fails(fn () -> (i2b(128))))
```

## Long and char to byte boundaries and range failures

```babble
def l2b = fn (x: long): byte -> (byte(x))
def c2b = fn (x: char): byte -> (byte(x))
assert(l2b(-128L) == -128 and l2b(127L) == 127)
assert(fails(fn () -> (l2b(-129L))) and fails(fn () -> (l2b(128L))))
assert(c2b('\u0000') == 0 and c2b('\u007f') == 127 and fails(fn () -> (c2b('\u0080'))))
```

## Float to byte truncation and NaN rejection

```babble
def f2b = fn (x: float): byte -> (byte(x))
assert(f2b(-128.9f) == -128 and f2b(127.9f) == 127)
assert(fails(fn () -> (f2b(-129.0f))) and fails(fn () -> (f2b(128.0f))) and fails(fn () -> (f2b(nanF))))
```

## Double to byte truncation and NaN rejection

```babble
def d2b = fn (x: double): byte -> (byte(x))
assert(d2b(-128.9) == -128 and d2b(127.9) == 127)
assert(fails(fn () -> (d2b(-129.0))) and fails(fn () -> (d2b(128.0))) and fails(fn () -> (d2b(nanD))))
```

## Int and char to short boundaries and range failures

```babble
def i2s = fn (x: int): short -> (short(x))
def c2s = fn (x: char): short -> (short(x))
assert(i2s(-32768) == -32768 and i2s(32767) == 32767)
assert(fails(fn () -> (i2s(-32769))) and fails(fn () -> (i2s(32768))))
assert(c2s('\u7fff') == 32767 and fails(fn () -> (c2s('\u8000'))))
```

## Long to short boundaries and range failures

```babble
def l2s = fn (x: long): short -> (short(x))
assert(l2s(-32768L) == -32768 and l2s(32767L) == 32767)
assert(fails(fn () -> (l2s(-32769L))) and fails(fn () -> (l2s(32768L))))
```

## Float to short truncation and NaN rejection

```babble
def f2s = fn (x: float): short -> (short(x))
assert(f2s(-32768.5f) == -32768 and f2s(32767.5f) == 32767)
assert(fails(fn () -> (f2s(-32769.0f))) and fails(fn () -> (f2s(32768.0f))) and fails(fn () -> (f2s(nanF))))
```

## Double to short truncation and NaN rejection

```babble
def d2s = fn (x: double): short -> (short(x))
assert(d2s(-32768.9) == -32768 and d2s(32767.9) == 32767)
assert(fails(fn () -> (d2s(-32769.0))) and fails(fn () -> (d2s(32768.0))) and fails(fn () -> (d2s(nanD))))
```

## Long to int boundaries and range failures

```babble
def l2i = fn (x: long): int -> (int(x))
assert(l2i(-2147483648L) == -2147483648 and l2i(2147483647L) == 2147483647)
assert(fails(fn () -> (l2i(-2147483649L))) and fails(fn () -> (l2i(2147483648L))))
```

## Float to int truncation, 2^31 cliff, and NaN rejection

```babble
def f2i = fn (x: float): int -> (int(x))
assert(f2i(-2147483648.0f) == -2147483648 and f2i(2147483520.0f) == 2147483520)
assert(fails(fn () -> (f2i(-2147483904.0f))) and fails(fn () -> (f2i(2147483648.0f))) and fails(fn () -> (f2i(nanF))))
```

## Double to int truncation and NaN rejection

```babble
def d2i = fn (x: double): int -> (int(x))
assert(d2i(-2147483648.9) == -2147483648 and d2i(2147483647.9) == 2147483647)
assert(fails(fn () -> (d2i(-2147483649.0))) and fails(fn () -> (d2i(2147483648.0))) and fails(fn () -> (d2i(nanD))))
```

## Float to long 2^63 cliff, -2^63 exactness, and Infinity/NaN

```babble
def f2l = fn (x: float): long -> (long(x))
assert(f2l(-9223372036854775808.0f) == -9223372036854775808L and f2l(-0.0f) == 0L)
assert(fails(fn () -> (f2l(9223372036854775808.0f))) and fails(fn () -> (f2l(-1.0e20f))))
assert(fails(fn () -> (f2l(nanF))) and fails(fn () -> (f2l(infF))))
```

## Double to long 2^63 cliff, -2^63 exactness, and Infinity/NaN

```babble
def d2l = fn (x: double): long -> (long(x))
assert(d2l(-9223372036854775808.0) == -9223372036854775808L and d2l(-0.0) == 0L)
assert(fails(fn () -> (d2l(9223372036854775808.0))) and fails(fn () -> (d2l(-1.0e20))))
assert(fails(fn () -> (d2l(nanD))) and fails(fn () -> (d2l(infD))))
```

## Byte and short to char boundaries and negative rejection

```babble
def b2c = fn (x: byte): char -> (char(x))
def s2c = fn (x: short): char -> (char(x))
assert(b2c(byte(127)) == '\u007f' and fails(fn () -> (b2c(byte(-1)))))
assert(s2c(short(32767)) == '\u7fff' and fails(fn () -> (s2c(short(-1)))))
```

## Int and long to char boundaries and out-of-range rejection

```babble
def i2c = fn (x: int): char -> (char(x))
def l2c = fn (x: long): char -> (char(x))
assert(i2c(65535) == '\uffff' and fails(fn () -> (i2c(-1))) and fails(fn () -> (i2c(65536))))
assert(l2c(65535L) == '\uffff' and fails(fn () -> (l2c(-1L))) and fails(fn () -> (l2c(65536L))))
```

## Sign-extension shift-pair elision to ProvenConvert

```babble
def u8 = fn (x: int): byte -> (byte((x << 24) >> 24))
def i16 = fn (x: int): short -> (short((x << 16) >> 16))
def low32 = fn (x: long): int -> (int((x << 32) >> 32))
assert(u8(255) == -1 and i16(65535) == -1 and low32(4294967295L) == -1)
```

## IntBounds mask promotion vs unsigned shift non-elision

```babble
def mChar = fn (x: int): char -> (char(x & 65535))
def badU8 = fn (x: int): byte -> (byte((x << 24) >>> 24))
assert(mChar(-1) == '\uffff' and badU8(127) == 127 and fails(fn () -> (badU8(255))))
```

## Nothrow conversion overloads infer nothrow effect on widening conversions

```babble
def widenAll = fn nothrow (b: byte, s: short, c: char, i: int, l: long, f: float): double -> (
    double(long(i) + long(s) + long(b) + long(c)) + double(l) + double(float(l)) + double(f) + double(float(i))
)
assert(widenAll(byte(1), short(2), '\u0003', 4, 5L, 0.5f) == 24.5)
```

## Compile-time constant folding of integral and float conversions

```babble
def constFoldOk = fn (): long -> (
    long(byte(12)) + long(short(300)) + long(int(400L)) +
        long(byte(12.9)) + long(short(-20.9)) + long(int(99.9)) + long(123.75) + long(double(1.5f))
)
assert(constFoldOk() == 927L)
assert(fails(fn () -> (byte(200))) and fails(fn () -> (short(99999))))
assert(fails(fn () -> (byte(200.0))) and fails(fn () -> (long(1.0e30))))
```

## Compile-time constant folding of char conversions

```babble
def constCharOk = fn (): long -> (
    long(byte('A')) + long(short('B')) + int('C') + long('D') + long(int(char(65))) + long(int(char('E')))
)
assert(constCharOk() == 400L and bool(true) and not bool(false) and fails(fn () -> (char(-1))))
```
