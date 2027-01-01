# BIP077-I4 & BIP078-I5: int.toUnsignedLong, std/math float ops, list factories/toArray/slice, and array/slice mismatch

## int.toUnsignedLong returns bounded long(0..4294967295L) (BIP077-D6)

```babble
# skip interpreter-lean: unsupported: 'long'
def a: long(0..4294967295L) = (0).toUnsignedLong()
def b: long(0..4294967295L) = (-1).toUnsignedLong()
def c: long(0..4294967295L) = (-2147483648).toUnsignedLong()
def d: long(0..4294967295L) = (2147483647).toUnsignedLong()
println(a, ",", b, ",", c, ",", d)
```

```stdout
0,4294967295,2147483648,2147483647
```

## std/math float overloads: rsqrt, log1p, expm1, tanh, lerp (BIP077-D6)

```babble
# skip interpreter-lean: unsupported: 'std/math'
def math = import("std/math")
assert(math.abs(math.rsqrt(4.0f) - 0.5f) < 1.0e-6f)
assert(math.abs(math.rsqrt(16.0) - 0.25) < 1.0e-12)
assert(math.abs(math.log1p(math.expm1(0.25f)) - 0.25f) < 1.0e-5f)
assert(math.abs(math.tanh(1.0f) - 0.7615942f) < 1.0e-5f)
assert(math.abs(math.lerp(2.0f, 10.0f, 0.25f) - 4.0f) < 1.0e-6f)
println("ok")
```

```stdout
ok
```

## list of T (len, init: val) and list of T (len, fn) factories (BIP077-D6)

```babble
# skip interpreter-lean: unsupported: 'list'
def xs = list of int (4, init: 7)
def ys = list(3, init: "a")
def zs = list of int (5, fn (i: int): int -> (i * i))
def f = fn (i: int): float -> (float(i) * 1.5f)
def fs = list of float (3, f)
def inf = list(3, fn (i: int): int -> (i + 10))
println(xs, " ", ys, " ", zs, " ", fs, " ", inf)
```

```stdout
[7, 7, 7, 7] [a, a, a] [0, 1, 4, 9, 16] [0.0, 1.5, 3.0] [10, 11, 12]
```

## 2-element list literals and function lists stay unaffected

```babble
# skip interpreter-lean: unsupported: 'list'
def empty = list of int (0, init: 99)
def pairBytes = list of byte (1, 2)
def f1 = fn (i: int): int -> (i + 1)
def f2 = fn (i: int): int -> (i + 2)
def fnList = list of (fn (int): int) (f1, f2)
println(empty, " ", pairBytes, " ", fnList.at(1)(10))
```

```stdout
[] [1, 2] 12
```

## 2-element unannotated function lists stay unaffected

```babble
# skip interpreter-lean: unsupported: 'list'
def f1 = fn (i: int): int -> (i + 1)
def inlineFns = list(fn (x: int): int -> (x + 1), fn (x: int): int -> (x * 3))
def mixedFns = list(f1, fn (x: int): int -> (x * 4))
println(inlineFns.at(1)(3), " ", mixedFns.at(1)(3))
```

```stdout
9 12
```

## list(len, init:) and list(len, fn) reject negative length

```babble
# skip interpreter-lean: unsupported: 'list'
def r1 = try (list of int (-1, init: 0); "ok") catch _ ("err")
def r2 = try (list of int (-2, fn (i: int): int -> (i)); "ok") catch _ ("err")
println(r1, ",", r2)
```

```stdout
err,err
```

## list of unique Box (n, init: box) is rejected statically

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a compile-time diagnostic
def Box = class (var x: int)
def b = Box(1)
def xs = list of mut unique Box (2, init: b)
```

```diagnostic
error[E0312]: Stored position cannot be unique: Box
  --> <input>:3:29
   |
 3 | def xs = list of mut unique Box (2, init: b)
   |                             ^^^

error[E0201]: Cannot implicitly freeze named binding b; use freeze(b)
  --> <input>:3:43
   |
 3 | def xs = list of mut unique Box (2, init: b)
   |                                           ^
```

## list.toArray returns typed mut unique array of T (BIP077-D6)

```babble
# skip interpreter-lean: unsupported: 'list'
def Pt = record (x: int, y: int)
def ai: mut unique array of int = list(10, 20, 30).toArray()
ai.at(1) = 99
def af: mut unique array of float = list(1.5f, 2.5f).toArray()
def pts: mut unique array of Pt = list(Pt(1, 2), Pt(3, 4)).toArray()
def empty: mut unique array of byte = (list of byte ()).toArray()
println(ai, " ", af, " ", pts.at(1).y, " ", empty.size())
```

```stdout
[10, 99, 30] [1.5, 2.5] 4 0
```

## list.slice returns fresh independent list with bounds checking (BIP077-D6)

```babble
# skip interpreter-lean: unsupported: 'list'
def xs = list(10, 20, 30, 40, 50)
def s1 = xs.slice(1, 4)
def s2 = xs.slice(3)
def s3 = xs.slice(start: 2, end: 2)
def s4 = xs.slice(end: 2, start: 0)
s1.set(0, 999)
println(xs, " ", s1, " ", s2, " ", s3, " ", s4)
```

```stdout
[10, 20, 30, 40, 50] [999, 30, 40] [40, 50] [] [10, 20]
```

## list.slice rejects out-of-bounds indices

```babble
# skip interpreter-lean: unsupported: 'list'
def xs = list(10, 20, 30)
def err1 = try (xs.slice(-1); "ok") catch _ ("oob")
def err2 = try (xs.slice(0, 4); "ok") catch _ ("oob")
def err3 = try (xs.slice(2, 1); "ok") catch _ ("iae")
println(err1, ",", err2, ",", err3)
```

```stdout
oob,oob,iae
```

## array.mismatch on primitives and references (BIP077-D6)

```babble
# skip interpreter-lean: unsupported: 'array'
def a = array.of(1, 2, 3, 4)
def b = array.of(1, 2, 9, 4)
def d = array.of(1, 2)
assert(a.mismatch(a) == -1 and a.mismatch(a.copyOf()) == -1)
assert(a.mismatch(b) == 2 and a.mismatch(d) == 2 and d.mismatch(a) == 2)
println(array.of("a", "b").mismatch(array.of("a", "x")))
```

```stdout
1
```

## array.mismatch IEEE-754 NaN and -0.0 parity (BIP077-D6)

```babble
# skip interpreter-lean: unsupported: 'array'
def nanF = 0.0f / 0.0f
def fa = array.of(1.0f, nanF, 0.0f)
def fb = array.of(1.0f, nanF, -0.0f)
assert(fa.mismatch(fb) == 2 and fa.mismatch(fa.copyOf()) == -1)
println("ok")
```

```stdout
ok
```

## array.copyTo overlap-safe forward and backward shifts (BIP077-D6)

```babble
# skip interpreter-lean: unsupported: 'array'
def buf = array of byte (6, fn (i: int): byte -> (byte.wrap(i + 1)))
buf.copyTo(buf, dstOff: 0, srcOff: 2, len: 4)
def fwd = buf.copyOf()
buf.copyTo(buf, dstOff: 2, srcOff: 0, len: 4)
println(fwd, " ", buf)
```

```stdout
[3, 4, 5, 6, 5, 6] [3, 4, 3, 4, 5, 6]
```

## slice.mismatch on primitives and strings (BIP078-D2)

```babble
# skip interpreter-lean: unsupported: 'slice'
def a = array.of(0, 10, 20, 30, 40)
def b = array.of(99, 10, 20, 35, 40)
assert(a.slice(1..<4).mismatch(b.slice(1..<4)) == 2)
assert(a.slice(1..<3).mismatch(b.slice(1..<3)) == -1)
assert(a.slice(1..<4).mismatch(a.slice(1..<3)) == 2)
println(array.of("x", "a", "b").slice(1..<3).mismatch(array.of("y", "a", "c").slice(1..<3)))
```

```stdout
1
```

## slice.mismatch IEEE-754 NaN and -0.0 parity (BIP078-D2)

```babble
# skip interpreter-lean: unsupported: 'slice'
def nanD = 0.0 / 0.0
def da = array.of(9.0, nanD, 0.0)
def db = array.of(8.0, nanD, -0.0)
assert(da.slice(1..<3).mismatch(db.slice(1..<3)) == 1)
assert(da.slice(1..<2).mismatch(db.slice(1..<2)) == -1)
println("ok")
```

```stdout
ok
```

## slice.copyTo overlap-safe forward and backward shifts (BIP078-D2)

```babble
# skip interpreter-lean: unsupported: 'slice'
def buf = array.of(1, 2, 3, 4, 5, 6)
def sl = buf.sliceMut(0..<6)
sl.copyTo(sl, dstOff: 2, srcOff: 0, len: 4)
def back = buf.copyOf()
sl.copyTo(sl, dstOff: 0, srcOff: 2, len: 4)
println(back, " ", buf)
```

```stdout
[1, 2, 1, 2, 3, 4] [1, 2, 3, 4, 3, 4]
```

## array.mismatch across byte, short, long, char, bool, half-floats

```babble
# skip interpreter-lean: unsupported: 'array'
assert(array.of(byte(1), byte(2)).mismatch(array.of(byte(1), byte(3))) == 1)
assert(array.of(short(1), short(2)).mismatch(array.of(short(1), short(2))) == -1)
assert(array.of(1L, 2L).mismatch(array.of(1L, 3L)) == 1)
assert(array.of('a', 'b').mismatch(array.of('a', 'c')) == 1)
assert(array.of(true, false).mismatch(array.of(true, true)) == 1)
println("ok")
```

```stdout
ok
```

## slice.mismatch across byte, short, long, char, bool, half-floats

```babble
# skip interpreter-lean: unsupported: 'slice'
assert(array.of(byte(1), byte(2)).asSlice().mismatch(array.of(byte(1), byte(3)).asSlice()) == 1)
assert(array.of(1L, 2L).asSlice().mismatch(array.of(1L, 3L).asSlice()) == 1)
assert(array.of(1.5f16, 2.5f16).asSlice().mismatch(array.of(1.5f16, 3.0f16).asSlice()) == 1)
assert(array.of(1.5bf16, 2.5bf16).asSlice().mismatch(array.of(1.5bf16, 2.5bf16).asSlice()) == -1)
println("ok")
```

```stdout
ok
```

## list(len, fn) forwards io effect and rejects impure callback in pure fn

```babble
# skip interpreter-lean: expects a compile-time diagnostic
def bad = fn (n: int): list of int -> (
    list of int (n, fn io (i: int): int -> (println(i); i))
)
```

```diagnostic
error[E0301]: Function bad violates pure guarantee (performs I/O or external mutation): mark function as io
  --> <input>:1:11
   |
 1 | | def bad = fn (n: int): list of int -> (
 2 | |     list of int (n, fn io (i: int): int -> (println(i); i))
 3 | | )
   | |^
```

## array.mismatch across double, float16, and bfloat16

```babble
# skip interpreter-lean: unsupported: 'array'
def da = array.of(1.0, 2.0)
def db = array.of(1.0, 3.0)
def h1 = array.of(1.0f16, 2.0f16)
def h2 = array.of(1.0f16, 2.0f16, 3.0f16)
def b1 = array.of(1.0bf16, 2.0bf16)
def b2 = array.of(1.0bf16, 4.0bf16)
assert(da.mismatch(db) == 1 and da.mismatch(da) == -1)
assert(h1.mismatch(h2) == 2 and b1.mismatch(b2) == 1)
println("ok")
```

```stdout
ok
```

## slice.mismatch across float and identity

```babble
# skip interpreter-lean: unsupported: 'slice'
def sf = array.of(1.0f, 2.0f).asSlice()
assert(sf.mismatch(sf) == -1 and sf.mismatch(array.of(1.0f, 3.0f).asSlice()) == 1)
println("ok")
```

```stdout
ok
```

## slice.mismatch across short, char, and bool

```babble
# skip interpreter-lean: unsupported: 'slice'
def ss = array.of(short(1), short(2)).asSlice()
def sc = array.of('a', 'b').asSlice()
def sz = array.of(true, false).asSlice()
assert(ss.mismatch(array.of(short(1), short(9)).asSlice()) == 1)
assert(sc.mismatch(array.of('a', 'z').asSlice()) == 1)
assert(sz.mismatch(array.of(true, true).asSlice()) == 1)
println("ok")
```

```stdout
ok
```

## Inline helper functions with array.mismatch and slice.mismatch

```babble
# skip interpreter-lean: unsupported: 'array'
def arrDiff = fn (a: array of int, b: array of int): int -> (a.mismatch(b))
def slDiff = fn (a: slice of int, b: slice of int): int -> (a.mismatch(b))
def a = array.of(1, 2, 3)
def b = array.of(1, 9, 3)
var sum = 0
for _ in 0..<2 do (
    sum += arrDiff(a, b) + slDiff(a.asSlice(), b.asSlice())
)
println(sum)
```

```stdout
4
```

## Bound methods for mismatch, toUnsignedLong, and list.slice

```babble
# skip interpreter-lean: unsupported: 'list'
# skip wasm: not portable: bound core method value
def da = array.of(1.0, 2.0)
def db = array.of(1.0, 3.0)
def sf = array.of(1.0f, 2.0f).asSlice()
def fm = da.mismatch
def bm = sf.mismatch
def ufn = (-1).toUnsignedLong
def sfn = list(10, 20, 30, 40).slice
println(fm(db), "|", fm(da), "|", bm(array.of(1.0f, 3.0f).asSlice()), "|", ufn(), "|", sfn(1, 3), "|", sfn(2))
```

```stdout
1|-1|1|4294967295|[20, 30]|[30, 40]
```

## Bound array.mismatch across integral primitive array kinds

```babble
# skip interpreter-lean: unsupported: 'array'
# skip wasm: not portable: bound core method value
def mb = array.of(byte(1), byte(2)).mismatch
def ms = array.of(short(1), short(2)).mismatch
def mi = array.of(1, 2).mismatch
def ml = array.of(1L, 2L).mismatch
assert(mb(array.of(byte(1), byte(3))) == 1 and ms(array.of(short(1), short(3))) == 1)
assert(mi(array.of(1, 3)) == 1 and ml(array.of(1L, 3L)) == 1)
```

## Bound array.mismatch across float, bool, and char array kinds

```babble
# skip interpreter-lean: unsupported: 'array'
# skip wasm: not portable: bound core method value
def mf = array.of(1.0f, 2.0f).mismatch
def mz = array.of(true, false).mismatch
def mc = array.of('a', 'b').mismatch
assert(mf(array.of(1.0f, 3.0f)) == 1 and mz(array.of(true, true)) == 1 and mc(array.of('a', 'c')) == 1)
```

## Bound array.copyTo with default and explicit ranges including zero length

```babble
# skip interpreter-lean: unsupported: 'array'
# skip wasm: not portable: bound core method value
def src = array.of(10, 20, 30)
def dst = array of int (5)
def cp = src.copyTo
cp(dst)
cp(dst, 3, 1, 2)
cp(dst, 0, 0, 0)
assert(dst.at(0) == 10 and dst.at(2) == 30 and dst.at(3) == 20 and dst.at(4) == 30)
```

## list(len, init:) and list(len, fn) with target-type hints and unannotated lambda

```babble
# skip interpreter-lean: unsupported: 'list'
def bounded: list of int(0..10) = list(3, init: 5)
def hinted: list of int = list(4, fn (i) -> (i * 2))
def f = fn (i: int): int -> (i + 1)
def hintedFn: list of int = list(3, f)
def nonFn: list of int = list(3, 7)
println(bounded, "|", hinted, "|", hintedFn, "|", nonFn)
```

```stdout
[5, 5, 5]|[0, 2, 4, 6]|[1, 2, 3]|[3, 7]
```

## list(len, fn) rejects callback with non-int parameter

```babble
# skip interpreter-lean: expects a compile-time diagnostic
def bad = list of int (3, fn (s: string): int -> (1))
```

```diagnostic
error[E0220]: Type error: array initializer parameter must accept int, got string
  --> <input>:1:27
   |
 1 | def bad = list of int (3, fn (s: string): int -> (1))
   |                           ^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Parenthesized list factory builds from a size and a function

```babble
# skip interpreter-lean: unsupported: 'list'
def xs = (list of double)(3, fn (i: int): double -> (i * 1.5))
assert(xs == list(0.0, 1.5, 3.0))
def ys = ((list))(2, fn (i) -> (i + 1))
assert(ys == list(1, 2))
def square = fn (i: int): int -> (i * i)
assert((list of int)(4, square) == list(0, 1, 4, 9))
```

## Parenthesized list factory fills from init

```babble
# skip interpreter-lean: unsupported: 'list'
assert((list of double)(3, init: 1.0) == list(1.0, 1.0, 1.0))
assert((list of int)(capacity: 3).isEmpty() and (list of int)(from: 0..<3).size() == 3)
```

## Collection factories held by a name

```babble
# skip interpreter-lean: unsupported: 'list'
def mk = list of int
assert(mk(3, fn (i: int): int -> (i * 2)) == list(0, 2, 4))
assert(mk(2, init: 7) == list(7, 7) and mk(5, 6) == list(5, 6))
def words = set of string
assert(words("a", "b").size() == 2 and words(capacity: 3).isEmpty())
def ages = map of (string, int)
assert(ages(entry("ada", 36)).get("ada") == 36)
```

## Collection factory returned by a function

```babble
# skip interpreter-lean: unsupported: 'list'
def ints = fn () -> (list of int)
assert(ints()(3, fn (i: int): int -> (i)) == list(0, 1, 2))
```

## Factory expression runs once, before the arguments

```babble
# skip interpreter-lean: unsupported: 'list'
var log = ""
def note = fn io (s: string): int -> (log += s; 2)
def xs = (discard(note("f")); list of int)(note("a"), fn (i: int): int -> (i))
assert(xs == list(0, 1) and log == "fa")
def ys = (discard(note("g")); list of int)(note("b"), init: 0)
assert(ys == list(0, 0) and log == "fagb")
```

## Effects of the factory expression count for the enclosing function

```babble
# skip interpreter-lean: expects a compile-time diagnostic
def f = fn (): list of int -> ((print("PWNED!"); list of int)(1, 2))
```

```diagnostic
error[E0301]: Function f violates pure guarantee (performs I/O or external mutation): mark function as io
  --> <input>:1:9
   |
 1 | def f = fn (): list of int -> ((print("PWNED!"); list of int)(1, 2))
   |         ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```
