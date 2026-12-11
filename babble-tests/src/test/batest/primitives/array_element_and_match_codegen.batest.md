# Nested array element types, primitive match equality, and non-negative modulo codegen

Covers `HirArrayElementType` nested array element kinds, `MatchEmitter` `long`/`float` `!=` and boxed constants, and `JvmOpEmitter` non-negative `mod`/`//` at `-O0`.

## Nested short, long, float, and double array element types

```babble
;; skip interpreter-lean: unsupported: 'array'
def aS = (array of array of short).of((array of short).of(short(1)))
def aL = (array of array of long).of((array of long).of(2L))
def aF = (array of array of float).of((array of float).of(float(1.5)))
def aD = (array of array of double).of((array of double).of(2.5))
assert(aS.get(0).get(0) == short(1) and aL.get(0).get(0) == 2L and aF.get(0).get(0) == float(1.5) and aD.get(0).get(0) == 2.5)
```

## Nested bool, char, nullable, and exception array element types

```babble
;; skip interpreter-lean: unsupported: char literal
def aB = (array of array of bool).of((array of bool).of(true))
def aC = (array of array of char).of((array of char).of('z'))
def aE = (array of exception).of(exception("e1"))
def aEE = (array of array of exception).of((array of exception).of(exception("e2")))
assert(aB.get(0).get(0) and aC.get(0).get(0) == 'z' and aE.size() == 1 and aEE.size() == 1)
```

## Nested nullable-int, list, and 3D array element types

```babble
;; skip interpreter-lean: unsupported: 'array'
def aN = (array of array of int?).of((array of int?).of(7))
def aLs = (array of array of list of int).of((array of list of int).of(list(3)))
def a3 = (array of array of array of int).of((array of array of int).of((array of int).of(9)))
assert(aN.get(0).get(0) == 7 and aLs.get(0).get(0).get(0) == 3 and a3.get(0).get(0).get(0) == 9)
```

## Match on long and float inequality and boxed byte/short patterns

```babble
;; skip interpreter-lean: unsupported: type float
def f = fn (l: long, fl: float, v: any): int -> (
    def r1 = match l case != 1L then (1) else (0)
    def r2 = match fl case != float(1.0) then (2) else (0)
    def r3 = match v case byte(1) then (4) case short(2) then (8) else (0)
    r1 + r2 + r3
)
assert(f(2L, float(2.0), byte(1)) == 7 and f(1L, float(1.0), short(2)) == 8)
```

## Nullable string switch run with explicit null arm

```babble
;; skip interpreter-lean: unsupported: 'match'
def f = fn (s: string?): int -> (
    match s case "a" then (1) case "b" then (2) case "c" then (3) case null then (4) else (0)
)
assert(f("b") == 2 and f(null) == 4 and f("z") == 0)
```

## Non-negative int and long modulo and floor-division by positive constants

```babble
def sumDiv = fn (): long -> (
    var si = 0
    for i in 0..5 then (si += (i mod 3) + (i // 3))
    var sl = 0L
    for j in 0L..5L then (sl += (j mod 3L) + (j // 3L))
    si + sl
)
assert(sumDiv() == 18L)
```
