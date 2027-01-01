# Moving elements between tensors and strided arrays for every dtype

References: `BIP108` (`BIP108-D2`, `BIP108-D8`).

```skip
interpreter-lean: unsupported: 'tensor'; unsupported: 'array'; unsupported: float literal
```

## float tensor copied into a 2-D array and into every other column of a wider one

```babble
# skip babblebabble: has no tensor runtime
def t = (tensor of (float, 2, 2)).of(1.0f, 2.0f, 3.0f, 4.0f).transpose()
def a = array of float (2, 2, init: 0.0f)
t.copyTo(a)
assert(a == (array of (float, 2, 2)).of(1.0f, 3.0f, 2.0f, 4.0f))
def w = array of float (2, 4, init: 0.0f)
t.copyTo(w.sliceMut(_, (0..<4).step(2)))
assert(w.at(0, 2) == 3.0f and w.at(1, 0) == 2.0f and w.at(1, 1) == 0.0f)
```

## float strided slice read as a tensor and copied back out

```babble
# skip babblebabble: has no tensor runtime
def a = (array of float).of(1.0f, 0.0f, 2.0f, 0.0f, 3.0f)
def t: tensor of (float, 3) = a.slice((0..<5).step(2))
assert(t.at(0) == 1.0f and t.at(1) == 2.0f and t.at(2) == 3.0f)
def back = array of float (3, init: 0.0f)
t.copyTo(back)
assert(back == (array of float).of(1.0f, 2.0f, 3.0f) and t.toArray() == back)
```

## double tensor copied into a 2-D array and into every other column of a wider one

```babble
# skip babblebabble: has no tensor runtime
def t = (tensor of (double, 2, 2)).of(1.0, 2.0, 3.0, 4.0).transpose()
def a = array of double (2, 2, init: 0.0)
t.copyTo(a)
assert(a == (array of (double, 2, 2)).of(1.0, 3.0, 2.0, 4.0))
def w = array of double (2, 4, init: 0.0)
t.copyTo(w.sliceMut(_, (0..<4).step(2)))
assert(w.at(0, 2) == 3.0 and w.at(1, 0) == 2.0 and w.at(1, 1) == 0.0)
```

## double strided slice read as a tensor and copied back out

```babble
# skip babblebabble: has no tensor runtime
def a = (array of double).of(1.0, 0.0, 2.0, 0.0, 3.0)
def t: tensor of (double, 3) = a.slice((0..<5).step(2))
assert(t.at(0) == 1.0 and t.at(1) == 2.0 and t.at(2) == 3.0)
def back = array of double (3, init: 0.0)
t.copyTo(back)
assert(back == (array of double).of(1.0, 2.0, 3.0) and t.toArray() == back)
```

## int tensor copied into a 2-D array and into every other column of a wider one

```babble
# skip babblebabble: has no tensor runtime
def t = (tensor of (int, 2, 2)).of(1, 2, 3, 4).transpose()
def a = array of int (2, 2, init: 0)
t.copyTo(a)
assert(a == (array of (int, 2, 2)).of(1, 3, 2, 4))
def w = array of int (2, 4, init: 0)
t.copyTo(w.sliceMut(_, (0..<4).step(2)))
assert(w.at(0, 2) == 3 and w.at(1, 0) == 2 and w.at(1, 1) == 0)
```

## int strided slice read as a tensor and copied back out

```babble
# skip babblebabble: has no tensor runtime
def a = (array of int).of(1, 0, 2, 0, 3)
def t: tensor of (int, 3) = a.slice((0..<5).step(2))
assert(t.at(0) == 1 and t.at(1) == 2 and t.at(2) == 3)
def back = array of int (3, init: 0)
t.copyTo(back)
assert(back == (array of int).of(1, 2, 3) and t.toArray() == back)
```

## long tensor copied into a 2-D array and into every other column of a wider one

```babble
# skip babblebabble: has no tensor runtime
def t = (tensor of (long, 2, 2)).of(1L, 2L, 3L, 4L).transpose()
def a = array of long (2, 2, init: 0L)
t.copyTo(a)
assert(a == (array of (long, 2, 2)).of(1L, 3L, 2L, 4L))
def w = array of long (2, 4, init: 0L)
t.copyTo(w.sliceMut(_, (0..<4).step(2)))
assert(w.at(0, 2) == 3L and w.at(1, 0) == 2L and w.at(1, 1) == 0L)
```

## long strided slice read as a tensor and copied back out

```babble
# skip babblebabble: has no tensor runtime
def a = (array of long).of(1L, 0L, 2L, 0L, 3L)
def t: tensor of (long, 3) = a.slice((0..<5).step(2))
assert(t.at(0) == 1L and t.at(1) == 2L and t.at(2) == 3L)
def back = array of long (3, init: 0L)
t.copyTo(back)
assert(back == (array of long).of(1L, 2L, 3L) and t.toArray() == back)
```

## float16 tensor copied into a 2-D array and into every other column of a wider one

```babble
# skip babblebabble: has no tensor runtime
def t = (tensor of (float16, 2, 2)).of(1.0f16, 2.0f16, 3.0f16, 4.0f16).transpose()
def a = array of float16 (2, 2, init: 0.0f16)
t.copyTo(a)
assert(a == (array of (float16, 2, 2)).of(1.0f16, 3.0f16, 2.0f16, 4.0f16))
def w = array of float16 (2, 4, init: 0.0f16)
t.copyTo(w.sliceMut(_, (0..<4).step(2)))
assert(w.at(0, 2) == 3.0f16 and w.at(1, 0) == 2.0f16 and w.at(1, 1) == 0.0f16)
```

## float16 strided slice read as a tensor and copied back out

```babble
# skip babblebabble: has no tensor runtime
def a = (array of float16).of(1.0f16, 0.0f16, 2.0f16, 0.0f16, 3.0f16)
def t: tensor of (float16, 3) = a.slice((0..<5).step(2))
assert(t.at(0) == 1.0f16 and t.at(1) == 2.0f16 and t.at(2) == 3.0f16)
def back = array of float16 (3, init: 0.0f16)
t.copyTo(back)
assert(back == (array of float16).of(1.0f16, 2.0f16, 3.0f16) and t.toArray() == back)
```

## bfloat16 tensor copied into a 2-D array and into every other column of a wider one

```babble
# skip babblebabble: has no tensor runtime
def t = (tensor of (bfloat16, 2, 2)).of(1.0bf16, 2.0bf16, 3.0bf16, 4.0bf16).transpose()
def a = array of bfloat16 (2, 2, init: 0.0bf16)
t.copyTo(a)
assert(a == (array of (bfloat16, 2, 2)).of(1.0bf16, 3.0bf16, 2.0bf16, 4.0bf16))
def w = array of bfloat16 (2, 4, init: 0.0bf16)
t.copyTo(w.sliceMut(_, (0..<4).step(2)))
assert(w.at(0, 2) == 3.0bf16 and w.at(1, 0) == 2.0bf16 and w.at(1, 1) == 0.0bf16)
```

## bfloat16 strided slice read as a tensor and copied back out

```babble
# skip babblebabble: has no tensor runtime
def a = (array of bfloat16).of(1.0bf16, 0.0bf16, 2.0bf16, 0.0bf16, 3.0bf16)
def t: tensor of (bfloat16, 3) = a.slice((0..<5).step(2))
assert(t.at(0) == 1.0bf16 and t.at(1) == 2.0bf16 and t.at(2) == 3.0bf16)
def back = array of bfloat16 (3, init: 0.0bf16)
t.copyTo(back)
assert(back == (array of bfloat16).of(1.0bf16, 2.0bf16, 3.0bf16) and t.toArray() == back)
```

## byte tensor copied into a 2-D array and into every other column of a wider one

```babble
# skip babblebabble: has no tensor runtime
def t = (tensor of (byte, 2, 2)).of(byte(1), byte(2), byte(3), byte(4)).transpose()
def a = array of byte (2, 2, init: byte(0))
t.copyTo(a)
assert(a == (array of (byte, 2, 2)).of(byte(1), byte(3), byte(2), byte(4)))
def w = array of byte (2, 4, init: byte(0))
t.copyTo(w.sliceMut(_, (0..<4).step(2)))
assert(w.at(0, 2) == byte(3) and w.at(1, 0) == byte(2) and w.at(1, 1) == byte(0))
```

## byte strided slice read as a tensor and copied back out

```babble
# skip babblebabble: has no tensor runtime
def a = (array of byte).of(byte(1), byte(0), byte(2), byte(0), byte(3))
def t: tensor of (byte, 3) = a.slice((0..<5).step(2))
assert(t.at(0) == byte(1) and t.at(1) == byte(2) and t.at(2) == byte(3))
def back = array of byte (3, init: byte(0))
t.copyTo(back)
assert(back == (array of byte).of(byte(1), byte(2), byte(3)) and t.toArray() == back)
```

## bool tensor copied into a 2-D array and into every other column of a wider one

```babble
# skip babblebabble: has no tensor runtime
def t = (tensor of (bool, 2, 2)).of(true, false, false, true).transpose()
def a = array of bool (2, 2, init: false)
t.copyTo(a)
assert(a == (array of (bool, 2, 2)).of(true, false, false, true))
def w = array of bool (2, 4, init: false)
t.copyTo(w.sliceMut(_, (0..<4).step(2)))
assert(w.at(0, 2) == false and w.at(1, 0) == false and w.at(1, 1) == false)
```

## bool strided slice read as a tensor and copied back out

```babble
# skip babblebabble: has no tensor runtime
def a = (array of bool).of(true, false, false, false, false)
def t: tensor of (bool, 3) = a.slice((0..<5).step(2))
assert(t.at(0) == true and t.at(1) == false and t.at(2) == false)
def back = array of bool (3, init: false)
t.copyTo(back)
assert(back == (array of bool).of(true, false, false) and t.toArray() == back)
```

## Tensors copied into shaped arrays and rank-1 columns

```babble
# skip babblebabble: has no tensor runtime
def t = (tensor of (float16, 2, 2)).of(1.0f16, 2.0f16, 3.0f16, 4.0f16)
assert(t.toArray() == (array of (float16, 2, 2)).of(1.0f16, 2.0f16, 3.0f16, 4.0f16))
assert(t.transpose().toArray().at(0, 1) == 3.0f16)
def b = (tensor of (bfloat16, 2, 2)).of(1.0bf16, 2.0bf16, 3.0bf16, 4.0bf16)
assert(b.transpose().toArray().at(0, 1) == 3.0bf16)
```

## An empty tensor copies into an empty array

```babble
# skip babblebabble: has no tensor runtime
def t = (tensor of (float, 0, 2)).zeros()
def a = array of float (0, 2)
t.copyTo(a)
def v = (tensor of (float, 0)).zeros()
def w = array of float (0)
v.copyTo(w.asSliceMut())
assert(a.size() == 0 and w.size() == 0)
```

## Copying a tensor into the wrong shape throws before writing

```babble
# skip babblebabble: has no tensor runtime
def t: tensor of (float, dyn, dyn) = (tensor of (float, 2, 3)).ones()
def dst: mut slice of (float, dyn, dyn) = array of float (3, 2).asSliceMut()
var threw = false
try (t.copyTo(dst)) catch (threw = true)
assert(threw and dst.at(0, 0) == 0.0f)
```

## Copying a vector into the wrong length throws before writing

```babble
# skip babblebabble: has no tensor runtime
def t: tensor of (float, dyn) = (tensor of (float, 3)).ones()
def dst: mut slice of float = array of float (2).asSliceMut()
var threw = false
try (t.copyTo(dst)) catch (threw = true)
assert(threw and dst.at(0) == 0.0f)
```

## Tensor views throw for an index or range outside a dynamic axis

```babble
# skip babblebabble: has no tensor runtime
def fails = fn volatile (f: fn volatile (): any?): bool -> (
    try (discard(f()); false) catch (true)
)
def t: tensor of (float, dyn, dyn) = (tensor of (float, 2, 3)).ones()
def far = literally (3)
assert(fails(fn () -> (t.at(0, far))) and fails(fn () -> (t.select(1, far))))
assert(fails(fn () -> (t.slice(far, _))) and fails(fn () -> (t.slice(_, 1..<4))))
```

## A null array converts to a null tensor

```babble
def f = fn (a: (array of (float, 2))?): bool -> (
    def t: (tensor of (float, 2))? = a
    t == null
)
assert(f(null) and not f(array.of(1.0f, 2.0f)))
```

## for loop reads each array of a list as a tensor

```babble
def rows = list((array of float).of(1.0f, 2.0f), (array of float).of(3.0f, 4.0f))
var s = 0.0f
for t: tensor of (float, 2) in rows do (
    def second = fn (): float -> (t.at(1))
    s += t.at(0) * second()
)
assert(s == 14.0f)
```

## for loop reads each row of an array and each chunk of an array as a tensor

```babble
var s = 0.0f
def rows = array.of((array of float).of(1.0f, 2.0f), (array of float).of(3.0f, 4.0f))
for t: tensor of (float, 2) in rows do (s += t.at(1))
assert(s == 6.0f)
for t: tensor of (float, dyn) in (array of float).of(1.0f, 2.0f, 3.0f).asSlice().chunks(2) do (
    s += t.at(0)
)
assert(s == 10.0f)
```

## for loop with a nullable tensor variable keeps null elements

```babble
def row = fn (present: bool): shared (array of (float, 2))? -> (
    if present then ((array of float).of(1.0f, 2.0f)) else (null)
)
def rows = list(row(true), row(false))
var nulls = 0
var s = 0.0f
for t: (tensor of (float, 2))? in rows do (if t == null then (nulls += 1) else (s += t.at(1)))
assert(nulls == 1 and s == 2.0f)
```

## for loop value that is an array becomes a tensor

```babble
def rows = fn (): list of (array of (float, 2)) -> (list((array of float).of(1.0f, 2.0f)))
def last: (tensor of (float, 2))? = for a in rows() do (a)
assert(last!.at(1) == 2.0f)
def same: (tensor of (float, 2))? = for t: tensor of (float, 2) in rows() do (t)
assert(same!.at(0) == 1.0f)
```

## Error: write to an array while the loop reads it as a tensor

```babble
# skip babblebabble: accepts an invalid program
def f = fn (rows: mut borrowed list of (mut shared array of (float, 2))): float -> (
    var s = 0.0f
    for t: tensor of (float, 2) in rows do (
        rows.get(0).set(1, 9.0f)
        s += t.at(1)
    )
    s
)
```

```diagnostic
error[E0306]: Cannot mutate buffer (mut method set) while borrowed as immutable tensor 't'
  --> <input>:4:9
   |
 4 |         rows.get(0).set(1, 9.0f)
   |         ^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: tensor view of a mutable array leaves the loop

```babble
# skip babblebabble: reports a different diagnostic
def f = fn (rows: mut borrowed list of (mut shared array of (float, 2))): shared tensor of (float, 2) -> (
    for t: tensor of (float, 2) in rows do (return t)
    (tensor of (float, 2)).zeros()
)
```

```diagnostic
error[E0306]: Cannot transfer const borrowed to const shared (return)
  --> <input>:2:45
   |
 2 |     for t: tensor of (float, 2) in rows do (return t)
   |                                             ^^^^^^^^
```

## Array may change once the loop no longer reads the tensor

```babble
def f = fn (rows: mut borrowed list of (mut shared array of (float, 2))): float -> (
    var s = 0.0f
    for t: tensor of (float, 2) in rows do (
        s += t.at(1)
        rows.get(0).set(1, 9.0f)
    )
    s
)
def rows = list of (mut shared array of (float, 2)) ((array of float).of(1.0f, 2.0f))
assert(f(rows) == 2.0f and rows.get(0).get(1) == 9.0f)
```

## Error: tensor called like a collection factory

```babble
# skip babblebabble: accepts an invalid program
def t = tensor(1.0f, 2.0f)
```

```diagnostic
error[E0214]: tensor is not callable (use tensor.of(...))
  --> <input>:1:9
   |
 1 | def t = tensor(1.0f, 2.0f)
   |         ^^^^^^^^^^^^^^^^^^
```

## Error: tensor called through a name

```babble
# skip babblebabble: accepts an invalid program
def make = tensor
print(make())
```

```diagnostic
error[E0214]: make is not callable (use tensor.of(...))
  --> <input>:2:7
   |
 2 | print(make())
   |       ^^^^^^
```
