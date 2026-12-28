# Cross-module inline exporter and receiver-local mut purity (`BIP061-I4`)

```babble
# babble module=xm_mut_a.ba
export def MutA = class (var seed: int, var flag: bool, var tag: string, def base: int = 5) (
    def derived: int = this.base * 2
    def withVarRet = fn mut (d: int): int -> (var t = this.seed + d; t = t + 1; this.seed = t; return t)
    def withIfNoElse = fn mut (d: int): null -> (if d > 0 then (this.seed = d); null)
    def withLogic = fn mut (a: bool, b: bool): bool -> (this.flag = (not a) or (a and b); this.flag & b | a)
    def withModDiv = fn mut (d: int): int -> (this.seed = (-d + ~d) % 7 + (this.derived // 2); this.seed)
    def withDbl = fn mut (d: double): double -> (this.seed = this.seed + 1; this.seed + d)
    def withStr = fn mut (s: string): bool -> (this.tag = this.tag + s; this.tag == s or this.tag != "z")
)
```

```babble
# babble module=xm_mut_b.ba
export def MutB = class (var seed: int) (
    def touch = fn mut (): MutB -> (this.seed = this.seed + 1; this)
    def withNarrow = fn mut (x: string?): int -> (def v = if x != null then (x.length()) else (0); this.seed = v; v)
    def withCast = fn mut (x: any): int -> (this.seed = x as int; this.seed)
    def withDivElse = fn mut (d: int): int -> (if d > 0 then (this.seed = d) else (this.seed = this.seed // d); this.seed)
    def withThrow = fn mut (d: int): int -> (if d < 0 then (throw exception("neg")); this.seed = d; d)
    def withCompound = fn mut (d: int): int -> (this.seed += d; this.seed)
    def withBlock = fn mut (d: int): int -> (this.seed = (def k = d + 1; k * 2); this.seed)
)
```

```babble
# babble module=xm_pat.ba
export def Pair = record (a: int, b: int)
export def mScalar = fn (x: int): int -> (match x case 0 or 1 then (1) case < 0 then (2) case 2..5 then (3) else (4))
export def mType = fn (x: any): int -> (match x case def n: int then (n) case is string then (2) else (0))
export def mMem = fn (x: int, xs: const list of int): bool -> (match x case in xs then (true) else (false))
export def mVal = fn (x: int, k: int): int -> (match x case (k + 1) then (1) else (0))
export def mNonBuiltin = fn (x: any): int -> (match x case is Pair then (1) else (0))
export def mRec = fn (p: Pair): int -> (match p case is Pair(def u, def v) then (u + v))
```

```babble
# babble module=xm_enum.ba
def Pair = import("xm_pat.ba").Pair
export def E = enum (
    def A
    def B
    def C
)
export def mSeq = fn (xs: const array of int): int -> (match xs case is array(def h, _) then (h) else (0))
export def mSeqBad = fn (xs: const array of Pair): int -> (match xs case is array(is Pair(def u, _)) then (u) else (0))
export def mEnum = fn (e: E): int -> (match e case E.A or E.B then (1) case E.C..E.C then (2))
export def mEnumOp = fn (e: E): int -> (e.ordinal)
export def mEnumConst = fn (): E -> (E.A)
export def mEnumRange = fn (): int -> (var n = 0; for _ in E.A..E.C do (n += 1); n)
```

```babble
# babble preamble
def ma = import("xm_mut_a.ba")
def mb = import("xm_mut_b.ba")
def mp = import("xm_pat.ba")
def me = import("xm_enum.ba")
```

```skip
babblebabble: reports a different diagnostic
interpreter-lean: virtual modules
```

## Receiver-local mut methods with var, return, logic, conversions, and string ops

```babble
def a = ma.MutA(1, false, "a")
assert(a.withVarRet(3) == 5 and a.withLogic(false, true) == true)
a.withIfNoElse(4)
assert(a.seed == 4 and a.withModDiv(2) == 7 and a.withDbl(1.5) == 9.5 and a.withStr("b") == true)
```

```diagnostic
warning[W0012]: Add explicit parentheses to clarify precedence between '&' and '|'
  --> xm_mut_a.ba:5:91
   |
 5 |     def withLogic = fn mut (a: bool, b: bool): bool -> (this.flag = (not a) or (a and b); this.flag & b | a)
   |                                                                                           ^^^^^^^^^^^^^ wrap in '(...)' inside '|'
```

## Receiver-local mut edge and rejection cases: self, narrow, cast, div, throw, block

```babble
def b = mb.MutB(10)
assert(same(b.touch(), b) and b.withNarrow("hi") == 2 and b.withNarrow(null) == 0)
assert(b.withCast(9) == 9 and b.withDivElse(-3) == -3 and b.withCompound(4) == 1 and b.withBlock(2) == 6)
assert(b.withThrow(1) == 1 and try (b.withThrow(-1)) catch _ (-1) == -1)
```

```diagnostic
warning[W0012]: Add explicit parentheses to clarify precedence between '&' and '|'
  --> xm_mut_a.ba:5:91
   |
 5 |     def withLogic = fn mut (a: bool, b: bool): bool -> (this.flag = (not a) or (a and b); this.flag & b | a)
   |                                                                                           ^^^^^^^^^^^^^ wrap in '(...)' inside '|'
```

## Cross-module exporter pattern and sequence self-containment checks

```babble
assert(mp.mScalar(1) == 1 and mp.mScalar(-2) == 2 and mp.mScalar(3) == 3 and mp.mScalar(9) == 4)
assert(mp.mType(7) == 7 and mp.mType("ok") == 2 and mp.mType(true) == 0)
assert(mp.mMem(2, list.of(1, 2)) and me.mSeq((array of int).of(9, 8)) == 9)
assert(me.mSeqBad((array of mp.Pair).of(mp.Pair(4, 5))) == 4)
```

```diagnostic
warning[W0012]: Add explicit parentheses to clarify precedence between '&' and '|'
  --> xm_mut_a.ba:5:91
   |
 5 |     def withLogic = fn mut (a: bool, b: bool): bool -> (this.flag = (not a) or (a and b); this.flag & b | a)
   |                                                                                           ^^^^^^^^^^^^^ wrap in '(...)' inside '|'
```

## Cross-module exporter record, value, non-builtin, and enum checks

```babble
assert(mp.mRec(mp.Pair(2, 3)) == 5 and mp.mVal(5, 4) == 1)
assert(mp.mNonBuiltin(mp.Pair(1, 2)) == 1 and mp.mNonBuiltin(1) == 0)
assert(me.mEnum(me.E.B) == 1 and me.mEnum(me.E.C) == 2)
assert(me.mEnumOp(me.E.C) == 2 and me.mEnumConst() == me.E.A and me.mEnumRange() == 3)
```

```diagnostic
warning[W0012]: Add explicit parentheses to clarify precedence between '&' and '|'
  --> xm_mut_a.ba:5:91
   |
 5 |     def withLogic = fn mut (a: bool, b: bool): bool -> (this.flag = (not a) or (a and b); this.flag & b | a)
   |                                                                                           ^^^^^^^^^^^^^ wrap in '(...)' inside '|'
```
