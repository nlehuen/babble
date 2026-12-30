# Every scalar element type in multi-dimensional arrays and strided slices

References: `BIP108` (`BIP108-D1`, `BIP108-D4`, `BIP108-D6`).

```skip
babblebabble: rejects a valid program; reports a different diagnostic
interpreter-lean: unsupported: 'array'; unsupported: float literal; expects a compile-time diagnostic
```

## double elements of a 2-D array are shared with its strided column view

```babble
def m = (array of (double, 2, 3)).of(1.0, 2.0, 3.0, 4.0, 5.0, 6.0)
def outer = m.sliceMut(_, (0..<3).step(2))
m.at(1, 2) = 40.5
outer.at(0, 1) = -1.5
assert(outer.at(1, 1) == 40.5 and m.at(0, 2) == -1.5 and m.at(1, 0) == outer.at(1, 0))
```

## float elements of a 2-D array are shared with its strided column view

```babble
def m = (array of (float, 2, 3)).of(1.0f, 2.0f, 3.0f, 4.0f, 5.0f, 6.0f)
def outer = m.sliceMut(_, (0..<3).step(2))
m.at(1, 2) = 40.5f
outer.at(0, 1) = -1.5f
assert(outer.at(1, 1) == 40.5f and m.at(0, 2) == -1.5f and m.at(1, 0) == outer.at(1, 0))
```

## long elements of a 2-D array are shared with its strided column view

```babble
def m = (array of (long, 2, 3)).of(1L, 2L, 3L, 4L, 5L, 6L)
def outer = m.sliceMut(_, (0..<3).step(2))
m.at(1, 2) = 4000000000L
outer.at(0, 1) = -7L
assert(outer.at(1, 1) == 4000000000L and m.at(0, 2) == -7L and m.at(1, 0) == outer.at(1, 0))
```

## byte elements of a 2-D array are shared with its strided column view

```babble
def m = (array of (byte, 2, 3)).of(byte(1), byte(2), byte(3), byte(4), byte(5), byte(6))
def outer = m.sliceMut(_, (0..<3).step(2))
m.at(1, 2) = byte(-128)
outer.at(0, 1) = byte(127)
assert(outer.at(1, 1) == byte(-128) and m.at(0, 2) == byte(127) and m.at(1, 0) == outer.at(1, 0))
```

## short elements of a 2-D array are shared with its strided column view

```babble
def m = (array of (short, 2, 3)).of(short(1), short(2), short(3), short(4), short(5), short(6))
def outer = m.sliceMut(_, (0..<3).step(2))
m.at(1, 2) = short(-300)
outer.at(0, 1) = short(300)
assert(outer.at(1, 1) == short(-300) and m.at(0, 2) == short(300) and m.at(1, 0) == outer.at(1, 0))
```

## char elements of a 2-D array are shared with its strided column view

```babble
def m = (array of (char, 2, 3)).of('a', 'b', 'c', 'd', 'e', 'f')
def outer = m.sliceMut(_, (0..<3).step(2))
m.at(1, 2) = 'Z'
outer.at(0, 1) = '!'
assert(outer.at(1, 1) == 'Z' and m.at(0, 2) == '!' and m.at(1, 0) == outer.at(1, 0))
```

## bool elements of a 2-D array are shared with its strided column view

```babble
def m = (array of (bool, 2, 3)).of(true, false, true, false, true, false)
def outer = m.sliceMut(_, (0..<3).step(2))
m.at(1, 2) = true
outer.at(0, 1) = false
assert(outer.at(1, 1) == true and m.at(0, 2) == false and m.at(1, 0) == outer.at(1, 0))
```

## 3-D array of double filled and written through one row of one plane

```babble
def cube = array of double (2, 2, 3, init: -1.5)
def row = cube.sliceMut(1, 0, _)
row.at(2) = 40.5
assert(cube.at(1, 0, 2) == 40.5 and cube.at(1, 1, 2) == -1.5 and row.at(0) == -1.5)
assert(row.toArray() == (array of double).of(-1.5, -1.5, 40.5))
```

## 3-D array of float filled and written through one row of one plane

```babble
def cube = array of float (2, 2, 3, init: -1.5f)
def row = cube.sliceMut(1, 0, _)
row.at(2) = 40.5f
assert(cube.at(1, 0, 2) == 40.5f and cube.at(1, 1, 2) == -1.5f and row.at(0) == -1.5f)
assert(row.toArray() == (array of float).of(-1.5f, -1.5f, 40.5f))
```

## 3-D array of long filled and written through one row of one plane

```babble
def cube = array of long (2, 2, 3, init: -7L)
def row = cube.sliceMut(1, 0, _)
row.at(2) = 4000000000L
assert(cube.at(1, 0, 2) == 4000000000L and cube.at(1, 1, 2) == -7L and row.at(0) == -7L)
assert(row.toArray() == (array of long).of(-7L, -7L, 4000000000L))
```

## 3-D array of byte filled and written through one row of one plane

```babble
def cube = array of byte (2, 2, 3, init: byte(127))
def row = cube.sliceMut(1, 0, _)
row.at(2) = byte(-128)
assert(cube.at(1, 0, 2) == byte(-128) and cube.at(1, 1, 2) == byte(127) and row.at(0) == byte(127))
assert(row.toArray() == (array of byte).of(byte(127), byte(127), byte(-128)))
```

## 3-D array of short filled and written through one row of one plane

```babble
def cube = array of short (2, 2, 3, init: short(300))
def row = cube.sliceMut(1, 0, _)
row.at(2) = short(-300)
assert(cube.at(1, 0, 2) == short(-300) and cube.at(1, 1, 2) == short(300) and row.at(0) == short(300))
assert(row.toArray() == (array of short).of(short(300), short(300), short(-300)))
```

## 3-D array of char filled and written through one row of one plane

```babble
def cube = array of char (2, 2, 3, init: '!')
def row = cube.sliceMut(1, 0, _)
row.at(2) = 'Z'
assert(cube.at(1, 0, 2) == 'Z' and cube.at(1, 1, 2) == '!' and row.at(0) == '!')
assert(row.toArray() == (array of char).of('!', '!', 'Z'))
```

## 3-D array of bool filled and written through one row of one plane

```babble
def cube = array of bool (2, 2, 3, init: false)
def row = cube.sliceMut(1, 0, _)
row.at(2) = true
assert(cube.at(1, 0, 2) == true and cube.at(1, 1, 2) == false and row.at(0) == false)
assert(row.toArray() == (array of bool).of(false, false, true))
```
