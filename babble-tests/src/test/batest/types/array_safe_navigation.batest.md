# Null-safe calls of rank-1 array and slice members

References: `BIP020-I3`, `BIP108` (`BIP108-D4`).

A null receiver yields null and leaves the arguments unevaluated.

```babble
# babble preamble
def row = fn (present: bool): (array of int)? -> (if present then ((array of int).of(3, 1, 2)) else (null))
def view = fn (present: bool): (slice of int)? -> (row(present)?.asSlice())
def bytes = fn (present: bool): (array of byte)? -> (
    if present then ((array of byte).of(3, 1, 2, 4)) else (null)
)
```

```skip
interpreter-lean: unsupported: 'array'; unsupported: char literal
```

## Element reads

```babble
assert(row(true)?.get(1) == 1 and row(true)?.at(2) == 2)
assert(row(false)?.get(1) == null and row(false)?.at(2) == null)
assert(view(true)?.get(1) == 1 and view(false)?.get(1) == null)
assert((row(true)?.get(0) otherwise 5) == 3 and (row(false)?.get(0) otherwise 5) == 5)
```

## Element reads of every storage kind

```babble
def d: (array of double)? = array.of(1.5, 2.5)
def s: (array of string)? = array.of("a", "b")
def c: (array of char)? = array.of('a', 'b')
def h: (array of float16)? = array.of(1.5f16, 2.0f16)
def z: (array of bool)? = array.of(true, false)
assert(d?.get(1) == 2.5 and s?.get(1) == "b" and c?.get(1) == 'b')
assert(h?.get(1) == 2.0f16 and z?.get(0) == true)
```

## Element reads of flag sets

```babble
def Perm = enum (
    def READ
    def WRITE
)
def a: (array of flagset of Perm)? = array.of((flagset of Perm)(Perm.READ), (flagset of Perm)(Perm.WRITE))
assert(a?.get(1) == (flagset of Perm)(Perm.WRITE))
```

## Index out of bounds

```babble
discard(row(true)?.get(7))
```

```error
java.lang.ArrayIndexOutOfBoundsException: Index 7 out of bounds for length 3
```

## Sizes and copies

```babble
assert(row(true)?.size() == 3 and row(false)?.size() == null and view(true)?.size() == 3)
assert(row(true)?.copyOf(2) == (array of int).of(3, 1) and row(false)?.copyOf(2) == null)
assert(row(true)?.copyOf() == row(true) and view(true)?.toArray() == row(true))
```

## Comparisons and hash codes

```babble
assert(row(true)?.mismatch((array of int).of(3, 1, 5)) == 2 and view(true)?.mismatch(view(true)!) == -1)
assert(row(true)?.equals(row(true)!) == true and row(false)?.equals(row(true)!) == null)
assert(row(true)?.hashCode() == row(true)!.hashCode() and view(false)?.hashCode() == null)
```

## Multi-byte reads

```babble
assert(bytes(true)?.getU16LE(0) == 259 and bytes(false)?.getU16LE(0) == null)
assert(bytes(true)?.getU8(3) == 4 and bytes(false)?.getU8(3) == null)
```

## Writes

```babble
def write = fn (a: mut borrowed (array of int)?) -> (
    discard(a?.set(0, 9))
    discard(a?.set(1, 8))
    discard(a?.fill(7, start: 2))
)
def a: mut array of int = (array of int).of(1, 2, 3, 4)
write(a)
write(null)
assert(a == (array of int).of(9, 8, 7, 7))
```

## Receiver and arguments run once, and not at all after null

```babble
var log = ""
def recv = fn io (present: bool): (array of int)? -> (log += "r"; row(present))
def index = fn io (): int -> (log += "i"; 1)
assert(recv(false)?.get(index()) == null and log == "r")
assert(recv(true)?.get(index()) == 1 and log == "rri")
```
