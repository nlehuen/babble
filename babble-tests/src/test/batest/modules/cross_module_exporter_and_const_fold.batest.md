# Cross-module inline exporter and constant-folding edge cases

Covers `CrossModuleInlineExporter` constants, static methods, and array/global checks, plus `HirConstFolder` constant conversions, unary operators, and constant `match` folding.

```babble
;; babble module=xm_const_a.ba
export def K_INT = 7
export def K_ALIAS = K_INT
export def K_STR = "hi"
var K_MUT = 1
export def R = record (x: int) ()
export def Box = class (var v: int) (
    def mkOther = fn (): R -> (R(this.v))
) static (
    def zero = fn (): int -> (0)
    def ov = overload (
        fn (x: int): int -> (x + 1),
        fn (x: string): int -> (x.length())
    )
)
export def useGlobal = fn volatile (): int -> (K_MUT)
export def setGlobal = fn io (): int -> (K_MUT = 2; K_MUT)
export def makePrimArr = fn (n: int): array of int -> (array of int(n))
export def makeRefArr = fn (): array of Box -> ((array of Box).of(Box(1)))
```

```skip
interpreter-lean: unsupported: char literal; unsupported: float literal; virtual modules; unsupported: 'match'; unsupported: 'double'
```

## Importing constants, static methods, globals, and arrays

```babble
def lib = import("xm_const_a.ba")
def b = lib.Box(3)
assert(lib.K_INT == 7 and lib.K_ALIAS == 7 and lib.K_STR == "hi" and b.mkOther().x == 3)
assert(lib.Box.zero() == 0 and lib.Box.ov(4) == 5 and lib.Box.ov("ab") == 2)
assert(lib.useGlobal() == 1 and lib.setGlobal() == 2)
assert(lib.makePrimArr(2).size() == 2 and lib.makeRefArr().size() == 1)
```

## Constant match folding across int, range, or, and membership

```babble
def mInt = match 3
    case 1 then ("a")
    case < 2 then ("b")
    case 2..4 then ("c")
    else ("d")
def mOr = match 5 case 1 | 5 then (10) else (0)
def mIn = match 4 case in list(2, 4, 6) then (20) else (0)
def mBind = match 9 case def v: int then (v + 1)
assert(mInt == "c" and mOr == 10 and mIn == 20 and mBind == 10)
```

## Constant match folding across string, char, and double

```babble
def mStr = match "bc" case "ab" then (1) case "bc" then (2) else (3)
def mCh = match 'b' case 'a' then (1) case 'b'..'d' then (2) else (3)
def mDbl = match 2.5 case 1.5 then (1) case 2.5 then (2) else (3)
assert(mStr == 2 and mCh == 2 and mDbl == 2)
```

## Constant unary operators

```babble
def b: byte = byte(5)
def s: short = short(6)
def i: int = 65
def l: long = 8L
def f: float = 1.5f
def d: double = 2.5
assert(-b == -5 and -s == -6 and -i == -65 and -l == -8L and -f == -1.5f and -d == -2.5)
assert(~i == -66 and ~l == -9L and not true == false)
```

## Constant primitive widening conversions

```babble
def b: byte = byte(5); def s: short = short(6); def c: char = 'A'
assert(short(b) == short(5) and int(b) == 5 and long(b) == 5L and float(b) == 5.0f and double(b) == 5.0)
assert(int(s) == 6 and int(c) == 65)
```

## Constant primitive narrowing and float conversions

```babble
def i: int = 65; def l: long = 8L; def f: float = 1.5f; def d: double = 2.5
assert(byte(i) == byte(65) and short(i) == short(65) and char(i) == 'A')
assert(float(i) == 65.0f and double(i) == 65.0 and int(l) == 8 and double(f) == 1.5 and int(d) == 2)
```

## Constant range method folding across int and long

```babble
def ri = fn (a: int, b: int) -> (a..b); def rxi = fn (a: int, b: int) -> (a..<b)
def rl = fn (a: long, b: long) -> (a..b)
assert((1..5).inclusive() and not (1..<5).inclusive())
assert(not (1..5).reversed().step(2).isEmpty() and ri(5, 1).isEmpty() and rxi(1, 1).isEmpty())
assert(not (1L..5L).isEmpty() and rl(5L, 1L).isEmpty())
assert((1..5).step(2).contains(3) and not (1..5).step(2).contains(4))
```

## Constant range method folding across char and double

```babble
def rc = fn (a: char, b: char) -> (a..b)
assert(not ('a'..'z').isEmpty() and rc('z', 'a').isEmpty())
assert(not (1.0..2.0).isEmpty() and (2.0..1.0).isEmpty())
```

## Constant string comparisons, div-by-zero guards, and pruned if/convert chains

```babble
assert("a" < "b" and "b" > "a" and "a" != "b" and "a" <= "a" and "b" >= "a")
def w: double = double(int(byte(3)))
def z: int? = if false then (1)
def p: double = if true then (1) else (2.5)
var d1 = false; try (1 // (1 - 1)) catch _ then (d1 = true)
var d2 = false; try (1L mod (1L - 1L)) catch _ then (d2 = true)
assert(w == 3.0 and z == null and p == 1.0 and d1 and d2)
```
