# BIP079: Unified dim synonym, where constraints, and named refinements (portable)

Non-tensor dependent records, `dim` (`int(>= 0)`), post-header `where` constraints, named
`of (field = dim)` refinements, and runtime `is`/`as` narrowing. Runs on JVM, Wasm, and
`babblebabble`.

```skip
lean: unsupported: BIP079 dim and where clauses
```

## dim is a built-in synonym for int(>= 0)

```babble
def n: dim = 4
def z: dim = 0
def pos: int(> 0) = 8
def acceptDim = fn (d: dim): int -> (d + 1)
def okCast: dim = (5 as dim)
def isOk = (5 is dim) and (0 is dim) and not (-1 is dim)
print("" + acceptDim(n) + "," + acceptDim(z) + "," + acceptDim(pos) + "," + okCast + "," + isOk)
```

```stdout
5,1,9,5,true
```

## Negative literal rejected for dim

```babble
# skip babblebabble: reports a different diagnostic
def bad: dim = -1
```

```diagnostic
error[E0201]: Type error: expected int(>= 0), got int
  --> <input>:1:16
   |
 1 | def bad: dim = -1
   |          --- expected type declared here
   |                ^^
```

## Non-tensor dependent record with where, refinements, var stripping, and is/as

```babble
def Shape = record (rows: dim, cols: dim, total: dim) where total == rows * cols
def exact: Shape of (rows = 3, cols = 4) = Shape(3, 4, 12)
def w: Shape = exact
def t1 = w is Shape of (rows = 3, total = 12)
def t2 = w is Shape of (rows = 5)
def c1 = (w as Shape of (cols = 4)).total
var m = Shape(2, 5, 10)
m = Shape(3, 4, 12)
print("" + t1 + "," + t2 + "," + c1 + "," + m.total)
```

```stdout
true,false,12,12
```

## Statically disproved where constraint is a compile-time error

```babble
# skip babblebabble: accepts an invalid program
def Cfg = record (H: dim, Hkv: dim, G: dim) where H == Hkv * G
Cfg(7, 2, 4)
```

```diagnostic
error[E0243]: Dimension constraint failed: expected H == G * Hkv, got 7 == 8
  --> <input>:2:1
   |
 2 | Cfg(7, 2, 4)
   | ^^^^^^^^^^^^
```

## Flow-sensitive dim equality narrowing makes dynamic where constructor nothrow

```babble
def Cfg = record (H: dim, Hkv: dim, G: dim) where H == Hkv * G
def tryMake = fn nothrow (h: dim, hkv: dim, g: dim): Cfg? -> (
    if h == hkv * g then (Cfg(h, hkv, g)) else (null)
)
print("" + (tryMake(8, 2, 4) != null) + "," + (tryMake(7, 2, 4) == null))
```

```stdout
true,true
```

## Dynamic where failure throws cleanly on non-tensor record

```babble
def Shape = record (rows: dim, cols: dim, total: dim) where total == rows * cols
def makeDyn = fn (r: dim, c: dim, t: dim): string -> (
    try ("ok:" + string(Shape(r, c, t).total)) catch _: exception ("err")
)
print(makeDyn(3, 4, 12) + "," + makeDyn(3, 4, 11))
```

```stdout
ok:12,err
```

## Runtime as failure on refined record throws cleanly

```babble
def Cfg = record (D: dim)
def checkCast = fn (c: Cfg): string -> (
    try ("ok:" + string((c as Cfg of (D = 8)).D)) catch _: exception ("mismatch")
)
print(checkCast(Cfg(8)) + "," + checkCast(Cfg(4)))
```

```stdout
ok:8,mismatch
```

## Passing unrefined record where refined type is required is rejected

```babble
# skip babblebabble: accepts an invalid program
def Cfg = record (D: dim)
def take4 = fn (c: Cfg of (D = 4)): int -> (c.D)
def f = fn (c: Cfg): int -> (take4(c))
```

```diagnostic
error[E0201]: Type error: expected Cfg of (D = 4), got Cfg
  --> <input>:3:36
   |
 3 | def f = fn (c: Cfg): int -> (take4(c))
   |                                    ^
```

## Uncaught dynamic where constraint failure reports runtime error

```babble
def Shape = record (rows: dim, cols: dim, total: dim) where total == cols * rows
def make = fn (r: dim, c: dim, t: dim): Shape -> (Shape(r, c, t))
make(3, 4, 11)
```

```error
Dimension constraint failed: total == cols * rows
```
