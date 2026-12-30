# Bulk operations on strided 1-D slices for every element type

References: `BIP108` (`BIP108-D4`, `BIP108-D10`).

```skip
babblebabble: rejects a valid program; reports a different diagnostic
interpreter-lean: unsupported: 'array'; unsupported: float literal; expects a compile-time diagnostic
```

## Strided fill of double leaves the elements between the steps alone

```babble
def a = (array of double).of(1.0, 2.0, 3.0, 4.0, 5.0, 6.0)
def odd = a.sliceMut((1..<6).step(2))
odd.fill(40.5)
assert(a == (array of double).of(1.0, 40.5, 3.0, 40.5, 5.0, 40.5))
odd.fill(-1.5, 1, 2)
assert(a.at(1) == 40.5 and a.at(3) == -1.5 and a.at(5) == 40.5)
```

## Strided double slices gather with toArray and scatter with copyTo

```babble
def a = (array of double).of(1.0, 2.0, 3.0, 4.0, 5.0, 6.0)
def even = a.slice((0..<6).step(2))
def out = even.toArray()
assert(out == (array of double).of(1.0, 3.0, 5.0))
out.asSlice().copyTo(a.sliceMut((1..<6).step(2)))
assert(a == (array of double).of(1.0, 1.0, 3.0, 3.0, 5.0, 5.0))
```

## Strided fill of float leaves the elements between the steps alone

```babble
def a = (array of float).of(1.0f, 2.0f, 3.0f, 4.0f, 5.0f, 6.0f)
def odd = a.sliceMut((1..<6).step(2))
odd.fill(40.5f)
assert(a == (array of float).of(1.0f, 40.5f, 3.0f, 40.5f, 5.0f, 40.5f))
odd.fill(-1.5f, 1, 2)
assert(a.at(1) == 40.5f and a.at(3) == -1.5f and a.at(5) == 40.5f)
```

## Strided float slices gather with toArray and scatter with copyTo

```babble
def a = (array of float).of(1.0f, 2.0f, 3.0f, 4.0f, 5.0f, 6.0f)
def even = a.slice((0..<6).step(2))
def out = even.toArray()
assert(out == (array of float).of(1.0f, 3.0f, 5.0f))
out.asSlice().copyTo(a.sliceMut((1..<6).step(2)))
assert(a == (array of float).of(1.0f, 1.0f, 3.0f, 3.0f, 5.0f, 5.0f))
```

## Strided fill of long leaves the elements between the steps alone

```babble
def a = (array of long).of(1L, 2L, 3L, 4L, 5L, 6L)
def odd = a.sliceMut((1..<6).step(2))
odd.fill(4000000000L)
assert(a == (array of long).of(1L, 4000000000L, 3L, 4000000000L, 5L, 4000000000L))
odd.fill(-7L, 1, 2)
assert(a.at(1) == 4000000000L and a.at(3) == -7L and a.at(5) == 4000000000L)
```

## Strided long slices gather with toArray and scatter with copyTo

```babble
def a = (array of long).of(1L, 2L, 3L, 4L, 5L, 6L)
def even = a.slice((0..<6).step(2))
def out = even.toArray()
assert(out == (array of long).of(1L, 3L, 5L))
out.asSlice().copyTo(a.sliceMut((1..<6).step(2)))
assert(a == (array of long).of(1L, 1L, 3L, 3L, 5L, 5L))
```

## Strided fill of byte leaves the elements between the steps alone

```babble
def a = (array of byte).of(byte(1), byte(2), byte(3), byte(4), byte(5), byte(6))
def odd = a.sliceMut((1..<6).step(2))
odd.fill(byte(-128))
assert(a == (array of byte).of(byte(1), byte(-128), byte(3), byte(-128), byte(5), byte(-128)))
odd.fill(byte(127), 1, 2)
assert(a.at(1) == byte(-128) and a.at(3) == byte(127) and a.at(5) == byte(-128))
```

## Strided byte slices gather with toArray and scatter with copyTo

```babble
def a = (array of byte).of(byte(1), byte(2), byte(3), byte(4), byte(5), byte(6))
def even = a.slice((0..<6).step(2))
def out = even.toArray()
assert(out == (array of byte).of(byte(1), byte(3), byte(5)))
out.asSlice().copyTo(a.sliceMut((1..<6).step(2)))
assert(a == (array of byte).of(byte(1), byte(1), byte(3), byte(3), byte(5), byte(5)))
```

## Strided fill of short leaves the elements between the steps alone

```babble
def a = (array of short).of(short(1), short(2), short(3), short(4), short(5), short(6))
def odd = a.sliceMut((1..<6).step(2))
odd.fill(short(-300))
assert(a == (array of short).of(short(1), short(-300), short(3), short(-300), short(5), short(-300)))
odd.fill(short(300), 1, 2)
assert(a.at(1) == short(-300) and a.at(3) == short(300) and a.at(5) == short(-300))
```

## Strided short slices gather with toArray and scatter with copyTo

```babble
def a = (array of short).of(short(1), short(2), short(3), short(4), short(5), short(6))
def even = a.slice((0..<6).step(2))
def out = even.toArray()
assert(out == (array of short).of(short(1), short(3), short(5)))
out.asSlice().copyTo(a.sliceMut((1..<6).step(2)))
assert(a == (array of short).of(short(1), short(1), short(3), short(3), short(5), short(5)))
```

## Strided fill of char leaves the elements between the steps alone

```babble
def a = (array of char).of('a', 'b', 'c', 'd', 'e', 'f')
def odd = a.sliceMut((1..<6).step(2))
odd.fill('Z')
assert(a == (array of char).of('a', 'Z', 'c', 'Z', 'e', 'Z'))
odd.fill('!', 1, 2)
assert(a.at(1) == 'Z' and a.at(3) == '!' and a.at(5) == 'Z')
```

## Strided char slices gather with toArray and scatter with copyTo

```babble
def a = (array of char).of('a', 'b', 'c', 'd', 'e', 'f')
def even = a.slice((0..<6).step(2))
def out = even.toArray()
assert(out == (array of char).of('a', 'c', 'e'))
out.asSlice().copyTo(a.sliceMut((1..<6).step(2)))
assert(a == (array of char).of('a', 'a', 'c', 'c', 'e', 'e'))
```

## Strided fill of bool leaves the elements between the steps alone

```babble
def a = (array of bool).of(true, false, true, false, true, false)
def odd = a.sliceMut((1..<6).step(2))
odd.fill(true)
assert(a == (array of bool).of(true, true, true, true, true, true))
odd.fill(false, 1, 2)
assert(a.at(1) == true and a.at(3) == false and a.at(5) == true)
```

## Strided bool slices gather with toArray and scatter with copyTo

```babble
def a = (array of bool).of(true, false, true, false, true, false)
def even = a.slice((0..<6).step(2))
def out = even.toArray()
assert(out == (array of bool).of(true, true, true))
out.asSlice().copyTo(a.sliceMut((1..<6).step(2)))
assert(a == (array of bool).of(true, true, true, true, true, true))
```

## Strided fill of int leaves the elements between the steps alone

```babble
def a = (array of int).of(1, 2, 3, 4, 5, 6)
def odd = a.sliceMut((1..<6).step(2))
odd.fill(-9)
assert(a == (array of int).of(1, -9, 3, -9, 5, -9))
odd.fill(70, 1, 2)
assert(a.at(1) == -9 and a.at(3) == 70 and a.at(5) == -9)
```

## Strided int slices gather with toArray and scatter with copyTo

```babble
def a = (array of int).of(1, 2, 3, 4, 5, 6)
def even = a.slice((0..<6).step(2))
def out = even.toArray()
assert(out == (array of int).of(1, 3, 5))
out.asSlice().copyTo(a.sliceMut((1..<6).step(2)))
assert(a == (array of int).of(1, 1, 3, 3, 5, 5))
```

## Strided fill of string leaves the elements between the steps alone

```babble
def a = (array of string).of("a", "b", "c", "d", "e", "f")
def odd = a.sliceMut((1..<6).step(2))
odd.fill("z")
assert(a == (array of string).of("a", "z", "c", "z", "e", "z"))
odd.fill("y", 1, 2)
assert(a.at(1) == "z" and a.at(3) == "y" and a.at(5) == "z")
```

## Strided string slices gather with toArray and scatter with copyTo

```babble
def a = (array of string).of("a", "b", "c", "d", "e", "f")
def even = a.slice((0..<6).step(2))
def out = even.toArray()
assert(out == (array of string).of("a", "c", "e"))
out.asSlice().copyTo(a.sliceMut((1..<6).step(2)))
assert(a == (array of string).of("a", "a", "c", "c", "e", "e"))
```

## Strided fill of float16 leaves the elements between the steps alone

```babble
def a = (array of float16).of(1.0f16, 2.0f16, 3.0f16, 4.0f16, 5.0f16, 6.0f16)
def odd = a.sliceMut((1..<6).step(2))
odd.fill(9.5f16)
assert(a == (array of float16).of(1.0f16, 9.5f16, 3.0f16, 9.5f16, 5.0f16, 9.5f16))
odd.fill(-2.0f16, 1, 2)
assert(a.at(1) == 9.5f16 and a.at(3) == -2.0f16 and a.at(5) == 9.5f16)
```

## Strided float16 slices gather with toArray and scatter with copyTo

```babble
def a = (array of float16).of(1.0f16, 2.0f16, 3.0f16, 4.0f16, 5.0f16, 6.0f16)
def even = a.slice((0..<6).step(2))
def out = even.toArray()
assert(out == (array of float16).of(1.0f16, 3.0f16, 5.0f16))
out.asSlice().copyTo(a.sliceMut((1..<6).step(2)))
assert(a == (array of float16).of(1.0f16, 1.0f16, 3.0f16, 3.0f16, 5.0f16, 5.0f16))
```

## Strided fill of bfloat16 leaves the elements between the steps alone

```babble
def a = (array of bfloat16).of(1.0bf16, 2.0bf16, 3.0bf16, 4.0bf16, 5.0bf16, 6.0bf16)
def odd = a.sliceMut((1..<6).step(2))
odd.fill(9.5bf16)
assert(a == (array of bfloat16).of(1.0bf16, 9.5bf16, 3.0bf16, 9.5bf16, 5.0bf16, 9.5bf16))
odd.fill(-2.0bf16, 1, 2)
assert(a.at(1) == 9.5bf16 and a.at(3) == -2.0bf16 and a.at(5) == 9.5bf16)
```

## Strided bfloat16 slices gather with toArray and scatter with copyTo

```babble
def a = (array of bfloat16).of(1.0bf16, 2.0bf16, 3.0bf16, 4.0bf16, 5.0bf16, 6.0bf16)
def even = a.slice((0..<6).step(2))
def out = even.toArray()
assert(out == (array of bfloat16).of(1.0bf16, 3.0bf16, 5.0bf16))
out.asSlice().copyTo(a.sliceMut((1..<6).step(2)))
assert(a == (array of bfloat16).of(1.0bf16, 1.0bf16, 3.0bf16, 3.0bf16, 5.0bf16, 5.0bf16))
```
