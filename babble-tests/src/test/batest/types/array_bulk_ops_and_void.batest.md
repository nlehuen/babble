# BIP077-I1: Implicit void return, array bulk ops/factories, collection copy, and stdlib parity

## Implicit void return discards trailing non-null statements (BIP077-D5)

```babble
def Acc = class () (
    var total: int = 0
    def add = fn mut (n: int): void -> (
        this.total += n
    )
    def addIfPos = fn mut (n: int): void -> (
        if n > 0 then (this.total += n) else (this.total -= 1)
    )
)
def a = Acc()
a.add(10)
a.addIfPos(5)
a.addIfPos(-3)
println(a.total)
```

```stdout
14
```

## Explicit return expr inside void function remains a compile error

```babble
# skip interpreter-lean: expects a compile-time diagnostic
def bad = fn (): void -> (
    return 42
)
```

```diagnostic
error[E0201]: Type error: expected null, got int
  --> <input>:2:12
   |
 2 |     return 42
   |            ^^
```

## array of T (len, init: val) supports primitives, floats, and bounded scalars

```babble
# skip interpreter-lean: unsupported: 'array'
def af = array of float (4, init: -1.5f)
def ab = array of int(> 0) (3, init: 7)
def ai = array(3, init: "hi")
println(af, " ", ab, " ", ai)
```

```stdout
[-1.5, -1.5, -1.5, -1.5] [7, 7, 7] [hi, hi, hi]
```

## array of T (len, fn) initializes elements with effect forwarding

```babble
# skip interpreter-lean: unsupported: 'array'
def P = record (x: int, y: int)
def pts = array of P (3, fn (i: int): P -> (P(i, i * 10)))
def xs = freeze(array of int (4, fn (i: int): int -> (i + 1)))
println(pts.get(2).y, ",", xs)
```

```stdout
20,[1, 2, 3, 4]
```

## array.fill, array.copyOf, and array.copyTo (including self-overlap)

```babble
# skip interpreter-lean: unsupported: 'array'
def a = array of int (5, fn (i: int): int -> (i + 1))
def b = a.copyOf()
def c = a.copyOf(7)
a.fill(9, 1, 4)
def d = array of int (5)
b.copyTo(d, 1, 2, 3)
b.copyTo(b, 1, 0, 4)
println(a, " ", c, " ", d, " ", b)
```

```stdout
[1, 9, 9, 9, 5] [1, 2, 3, 4, 5, 0, 0] [0, 3, 4, 5, 0] [1, 1, 2, 3, 4]
```

## array.fill and copyTo reject out-of-bounds ranges

```babble
# skip interpreter-lean: unsupported: 'array'
def a = array of int (4)
def b = array of int (2)
var errs = 0
try (a.fill(1, -1, 2)) catch (errs += 1)
try (a.fill(1, 3, 2)) catch (errs += 1)
try (a.fill(1, 0, 5)) catch (errs += 1)
try (a.copyTo(b, 0, 0, 3)) catch (errs += 1)
try (discard(a.copyOf(-1))) catch (errs += 1)
println(errs)
```

```stdout
5
```

## array.copyOf rejects growing non-defaultable arrays

```babble
# skip interpreter-lean: unsupported: 'array'
def a = array of string (2, init: "x")
def trunc = a.copyOf(1)
var threw = false
try (discard(a.copyOf(4))) catch (threw = true)
println(trunc, ",", threw)
```

```stdout
[x],true
```

## list, set, sortedset .copy() returns fresh mutable copy

```babble
# skip interpreter-lean: unsupported: 'list'
def l1 = list(1, 2); def l2 = l1.copy(); l2.add(3)
def s1 = set(1, 2); def s2 = s1.copy(); s2.add(3)
def ss1 = sortedset(3, 1); def ss2 = ss1.copy(); ss2.add(2)
println(l1.size(), l2.size(), s1.size(), s2.size(), ss1.size(), ss2.size())
```

```stdout
232323
```

## map and sortedmap .copy() returns fresh mutable copy

```babble
# skip interpreter-lean: unsupported: 'map'
def m1 = map(entry("a", 1)); def m2 = m1.copy(); m2.put("b", 2)
def sm1 = sortedmap(entry("b", 2)); def sm2 = sm1.copy(); sm2.put("a", 1)
println(m1.size(), m2.size(), sm1.size(), sm2.size())
```

```stdout
1212
```

## std/math float overloads, fma, and fastExp

```babble
# skip interpreter-lean: unsupported: 'import'
def math = import("std/math")
println(math.sqrt(16.0f), ",", math.pow(2.0f, 3.0f), ",", math.fma(2.0f, 3.0f, 4.0f), ",", math.fma(2.0, 3.0, 4.0))
def e0 = math.fastExp(0.0f)
def eNan = math.fastExp(0.0f / 0.0f)
println(e0 > 0.999f and e0 < 1.001f, ",", math.isNaN(eNan))
```

```stdout
4.0,8.0,10.0,10.0
true,true
```

## std/parallel float array fill and mapInPlace

```babble
# skip interpreter-lean: unsupported: 'import'
def par = import("std/parallel")
def pf = array of float (4)
par.fill(pf, fn threadsafe (i: int): float -> (float(i + 1)))
par.mapInPlace(pf, fn threadsafe (x: float): float -> (x * 2.0f))
println(pf)
```

```stdout
[2.0, 4.0, 6.0, 8.0]
```

## std/parallel byte and bool array map and filter

```babble
# skip interpreter-lean: unsupported: 'import'
def par = import("std/parallel")
def pb = array of byte (3, fn (i: int): byte -> (byte.wrap(i + 1)))
def ps = par.map(pb, fn threadsafe (b: byte): int -> (b.toUnsignedInt()))
def pbool = array of bool (3, fn (i: int): bool -> (i != 1))
def keep = par.filter(pbool, fn threadsafe (v: bool): bool -> (v))
println(ps, " ", keep.size())
```

```stdout
[1, 2, 3] 2
```

## Whole copy of an array of strings

```babble
# skip interpreter-lean: unsupported: 'array'
def a = array.of("a", "b")
println(a.copyOf())
```

```stdout
[a, b]
```
