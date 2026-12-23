# BIP077-I4: Tensor materialization (toArray, toList, copyTo)

## tensor.toArray and tensor.toList on contiguous and transposed tensors (BIP077-D4)

```babble
# skip babblebabble: unsupported: 'tensor'
# skip interpreter-lean: unsupported: 'tensor'
def tf = (tensor of (float, 2, 3)).of(1.0f, 2.0f, 3.0f, 4.0f, 5.0f, 6.0f)
def fa: mut unique array of float = tf.toArray()
fa.at(0) = 99.0f
assert(tf.get(0, 0) == 1.0f)
def ft = tf.transpose(0, 1)
assert(not ft.isContiguous())
println(fa.at(0), "|", ft.toArray(), "|", ft.toList())
```

```stdout
99.0|[1.0, 4.0, 2.0, 5.0, 3.0, 6.0]|[1.0, 4.0, 2.0, 5.0, 3.0, 6.0]
```

## tensor.toArray across all scalar dtypes (BIP077-D4)

```babble
# skip babblebabble: unsupported: 'tensor'
# skip interpreter-lean: unsupported: 'tensor'
def ti = (tensor of (int, 2)).of(10, 20).toArray()
def td = (tensor of (double, 2)).of(1.5, 2.5).toArray()
def tl = (tensor of (long, 2)).of(100L, 200L).toArray()
def ts = (tensor of (short, 2)).of(short(7), short(8)).toArray()
def tb = (tensor of (byte, 2)).of(byte(3), byte(4)).toArray()
def tz = (tensor of (bool, 2)).of(true, false).toArray()
println(ti, td, tl, ts, tb, tz)
```

```stdout
[10, 20][1.5, 2.5][100, 200][7, 8][3, 4][true, false]
```

## tensor.toArray and copyTo on half-floats (BIP077-D4)

```babble
# skip babblebabble: unsupported: 'tensor'
# skip interpreter-lean: unsupported: 'tensor'
def th = (tensor of (float16, 2)).of(1.5f16, 2.5f16)
def tbf = (tensor of (bfloat16, 2)).of(1.5bf16, 2.5bf16)
def dstH = array of float16 (2)
th.copyTo(dstH)
println(th.toArray(), "|", tbf.toArray(), "|", dstH)
```

```stdout
[1.5, 2.5]|[1.5, 2.5]|[1.5, 2.5]
```

## tensor.copyTo supports offset, strided views, and bounds checking (BIP077-D4)

```babble
# skip babblebabble: unsupported: 'tensor'
# skip interpreter-lean: unsupported: 'tensor'
def t = (tensor of (float, 2, 2)).of(1.0f, 2.0f, 3.0f, 4.0f)
def dst = array of float (6, init: -1.0f)
t.copyTo(dst, 1)
def dst2 = array of float (4)
t.transpose(0, 1).copyTo(dst2)
def oob1 = try (t.copyTo(dst, -1); "ok") catch _ ("oob")
def oob2 = try (t.copyTo(dst, 3); "ok") catch _ ("oob")
println(dst, "|", dst2, "|", oob1, ",", oob2)
```

```stdout
[-1.0, 1.0, 2.0, 3.0, 4.0, -1.0]|[1.0, 3.0, 2.0, 4.0]|oob,oob
```

## tensor.copyTo rejects const destination array statically

```babble
# skip babblebabble: expects a front-end error
# skip interpreter-lean: expects a compile-time diagnostic
def t = (tensor of (float, 2)).of(1.0f, 2.0f)
def dst: const array of float = freeze(array of float (2))
t.copyTo(dst)
```

```diagnostic
error[E0306]: Cannot pass const borrowed value to mut borrowed parameter
  --> <input>:3:10
   |
 3 | t.copyTo(dst)
   |          ^^^
```

## tensor.copyTo is preserved across -O2 optimization and covers strided scalar dtypes

```babble
# skip babblebabble: unsupported: 'tensor'
# skip interpreter-lean: unsupported: 'tensor'
def dstI = array of int (4)
(tensor of (int, 2, 2)).of(1, 2, 3, 4).transpose(0, 1).copyTo(dstI)
def dstD = array of double (4)
(tensor of (double, 2, 2)).of(1.0, 2.0, 3.0, 4.0).transpose(0, 1).copyTo(dstD)
def dstL = array of long (4)
(tensor of (long, 2, 2)).of(1L, 2L, 3L, 4L).transpose(0, 1).copyTo(dstL)
println(dstI, "|", dstD, "|", dstL)
```

```stdout
[1, 3, 2, 4]|[1.0, 3.0, 2.0, 4.0]|[1, 3, 2, 4]
```
