# AEGraph Helper Ops, Materialization, Conversion, and Builder Cases

References: BIP027, BIP042, BIP057, BIP096-I1, AeGraph, AeGraphBuilder, AeGraphExtractor, ConversionRules

## AeGraphBuilder EnumOp constant folding and dynamic paths

```babble
# skip interpreter-lean: unsupported: 'enum', 'flagset', 'float', 'try', 'while', 'for'
def Kind = enum of int ( def A = 10; def B = 20 )
def enumOps = fn (k: Kind): int -> (
    Kind.A.ordinal + k.ordinal + Kind.B.name.length() + k.value + Kind.values().size()
)
assert(enumOps(Kind.B) == 24)
```

```hir
;; hir -O0 fn=enumOps
fn enumOps (k:obj) -> int {pure unique}
  (+:int (+:int (+:int (+:int (enum-op.ordinal (enum-const Kind.A#0)) (enum-op.ordinal var(k))) (jcall String.length (enum-op.name (enum-const Kind.B#1)))) (enum-op.value var(k))) (jcall List.size (enum-op.values name(Kind))))
```

```hir
;; hir -O1 fn=enumOps
fn enumOps (k:obj) -> int {pure unique}
  (+:int (+:int (+:int (enum-op.ordinal var(k)) 1:int) (enum-op.value var(k))) (jcall List.size (enum-op.values name(Kind))))
```

```hir
;; hir -O2 fn=enumOps
fn enumOps (k:obj) -> int {pure unique}
  (+:int (+:int (+:int (enum-op.ordinal var(k)) 1:int) (enum-op.value var(k))) (jcall List.size (enum-op.values name(Kind))))
```

## AeGraphBuilder FlagSetOp constant folding and dynamic paths

```babble
# skip interpreter-lean: unsupported: 'enum', 'flagset', 'float', 'try', 'while', 'for'
def Perm = enum ( def R; def W; def X )
def flagOps = fn (dyn: flagset of Perm): int -> (
    def p1 = flagset(Perm.R, Perm.W); def p2 = p1 & (~flagset(Perm.W))
    if (Perm.R in p2) and (Perm.X in dyn) then (p2.size() + dyn.size()) else (0)
)
assert(flagOps(flagset(Perm.X)) == 2)
```

```hir
;; hir -O0 fn=flagOps
fn flagOps (dyn:int) -> int {nothrow unique}
  (def p1 (|:int (flagset-op.enum_bit Perm (enum-const Perm.R#0)) (flagset-op.enum_bit Perm (enum-const Perm.W#1))))
  (def p2 (&:int var(p1) (^:int (flagset-op.enum_bit Perm (enum-const Perm.W#1)) 7:int)))
  (if (and (!=:bool (&:int (flagset-op.enum_bit Perm (enum-const Perm.R#0)) var(p2)) 0:int) (!=:bool (&:int (flagset-op.enum_bit Perm (enum-const Perm.X#2)) var(dyn)) 0:int)) (block (+:int (flagset-op.size Perm var(p2)) (flagset-op.size Perm var(dyn)))) (block 0:int))
```

```hir
;; hir -O1 fn=flagOps
fn flagOps (dyn:int) -> int {nothrow unique}
  (if (!=:bool (&:int 4:int var(dyn)) 0:int) (+:int (flagset-op.size Perm var(dyn)) 1:int) 0:int)
```

```hir
;; hir -O2 fn=flagOps
fn flagOps (dyn:int) -> int {nothrow unique}
  (if (!=:bool (&:int 4:int var(dyn)) 0:int) (+:int (flagset-op.size Perm var(dyn)) 1:int) 0:int)
```

## Widening constants, negation, bitwise not, and coercions

```babble
# skip interpreter-lean: unsupported: 'enum', 'flagset', 'float', 'try', 'while', 'for'
def aeUnaryConv = fn (x: int, b: bool): long -> (
    def c1: long = 1
    def u1 = -(-x) + ~(~x) + (if not (not b) then (1) else (0))
    def f1 = (x // 2) + (x % 3) + (x << 1) + (x >> 1) + (x >>> 1)
    c1 + long(u1 + f1)
)
assert(aeUnaryConv(8, true) == 48L)
```

```hir
;; hir -O0 fn=aeUnaryConv
fn aeUnaryConv (x:int, b:bool) -> long {nothrow unique}
  (def c1 1:long)
  (def u1 (+:int (+:int (neg (neg var(x))) (bitnot (bitnot var(x)))) (if (not (not var(b))) (block 1:int) (block 0:int))))
  (def f1 (+:int (+:int (+:int (+:int (//:int var(x) 2:int) (%:int var(x) 3:int)) (<<:int var(x) 1:int)) (>>:int var(x) 1:int)) (>>>:int var(x) 1:int)))
  (+:long var(c1) (proven-convert[long] (+:int var(u1) var(f1))))
```

```hir
;; hir -O1 fn=aeUnaryConv
fn aeUnaryConv (x:int, b:bool) -> long {nothrow unique}
  (def u1 (+:int (+:int var(x) var(x)) (if var(b) 1:int 0:int)))
  (def f1 (+:int (+:int (+:int (+:int (//:int var(x) 2:int) (%:int var(x) 3:int)) (<<:int var(x) 1:int)) (>>:int var(x) 1:int)) (>>>:int var(x) 1:int)))
  (+:long (proven-convert[long] (+:int var(u1) var(f1))) 1:long)
```

```hir
;; hir -O2 fn=aeUnaryConv
fn aeUnaryConv (x:int, b:bool) -> long {nothrow unique}
  (def u1 (+:int (+:int var(x) var(x)) (if var(b) 1:int 0:int)))
  (def f1 (+:int (+:int (+:int (+:int (//:int var(x) 2:int) (%:int var(x) 3:int)) (<<:int var(x) 1:int)) (>>:int var(x) 1:int)) (>>>:int var(x) 1:int)))
  (+:long (proven-convert[long] (+:int var(u1) var(f1))) 1:long)
```

## Widened constants, effectful narrow, and opaque arithmetic folding

```babble
# skip interpreter-lean: unsupported: 'enum', 'flagset', 'float', 'try', 'while', 'for'
def widenAndNarrow = fn (k: int, x: any): long -> (
    def w: long = 5; def d: double = 2
    def z = if k > 0 then (0 * (k - 1)) else (1)
    def b = if x is int then (x + 1) else (0)
    w + long(d) + long(z + b)
)
assert(widenAndNarrow(2, 4) == 12L)
```

```hir
;; hir -O0 fn=widenAndNarrow
fn widenAndNarrow (k:int, x:obj) -> long {pure unique}
  (def w 5:long)
  (def d (widen[double] 2:int))
  (def z (if (>:bool var(k) 0:int) (block (*:int 0:int (-:int var(k) 1:int))) (block 1:int)))
  (def b (if (is var(x) int) (block (+:int (narrow.is[int] var(x)) 1:int)) (block 0:int)))
  (+:long (+:long var(w) (convert.checked[long] var(d))) (proven-convert[long] (+:int var(z) var(b))))
```

```hir
;; hir -O1 fn=widenAndNarrow
fn widenAndNarrow (k:int, x:obj) -> long {pure unique}
  (def z (if (>:bool var(k) 0:int) 0:int 1:int))
  (def b (if (is var(x) int) (+:int (narrow.is[int] var(x)) 1:int) 0:int))
  (+:long (proven-convert[long] (+:int var(z) var(b))) 7:long)
```

```hir
;; hir -O2 fn=widenAndNarrow
fn widenAndNarrow (k:int, x:obj) -> long {pure unique}
  (def z (if (>:bool var(k) 0:int) 0:int 1:int))
  (def b (if (is var(x) int) (+:int (narrow.is[int] var(x)) 1:int) 0:int))
  (+:long (proven-convert[long] (+:int var(z) var(b))) 7:long)
```

## Primitive as cast with redundant arithmetic

```babble
# skip interpreter-lean: unsupported: 'enum', 'flagset', 'float', 'try', 'while', 'for'
def asCastAe = fn (x: any): int -> ( def v = (x as int) + 0; v + 1 - 1 )
assert(asCastAe(7) == 7)
```

```hir
;; hir -O0 fn=asCastAe
fn asCastAe (x:obj) -> int {pure unique}
  (def v (+:int (as var(x) int|int|) 0:int))
  (-:int (+:int var(v) 1:int) 1:int)
```

```hir
;; hir -O1 fn=asCastAe
fn asCastAe (x:obj) -> int {pure unique}
  (def v (as var(x) int|int|))
  var(v)
```

```hir
;; hir -O2 fn=asCastAe
fn asCastAe (x:obj) -> int {pure unique}
  (def v (+:int (as var(x) int|int|) 0:int))
  var(v)
```

## Bitwise shifts, floor div, mod, and materialize unary rewrites

```babble
def opsMat = fn (x: int, y: int, b: bool): int -> (
    def a = (x << 1) + (x >> 1) + (x >>> 1)
    def q = (y // 2) + (y % 3) + (1 + x)
    def c = (if (b == false) then (1) else (2)) + (x ^ -1) + ~(~x)
    (a + q) - (x << 1) + c
)
assert(opsMat(8, 7, false) == 21)
```

```hir
;; hir -O0 fn=opsMat
fn opsMat (x:int, y:int, b:bool) -> int {nothrow unique}
  (def a (+:int (+:int (<<:int var(x) 1:int) (>>:int var(x) 1:int)) (>>>:int var(x) 1:int)))
  (def q (+:int (+:int (//:int var(y) 2:int) (%:int var(y) 3:int)) (+:int 1:int var(x))))
  (def c (+:int (+:int (if (==:bool var(b) false:bool) (block 1:int) (block 2:int)) (^:int var(x) -1:int)) (bitnot (bitnot var(x)))))
  (+:int (-:int (+:int var(a) var(q)) (<<:int var(x) 1:int)) var(c))
```

```hir
;; hir -O1 fn=opsMat
fn opsMat (x:int, y:int, b:bool) -> int {nothrow unique}
  (def a (+:int (+:int (<<:int var(x) 1:int) (>>:int var(x) 1:int)) (>>>:int var(x) 1:int)))
  (def q (+:int (+:int (//:int var(y) 2:int) (%:int var(y) 3:int)) (+:int var(x) 1:int)))
  (def c (+:int (+:int (if (==:bool var(b) false:bool) 1:int 2:int) (bitnot var(x))) var(x)))
  (+:int (-:int (+:int var(a) var(q)) (<<:int var(x) 1:int)) var(c))
```

```hir
;; hir -O2 fn=opsMat
fn opsMat (x:int, y:int, b:bool) -> int {nothrow unique}
  (block
    (def $cse0 (<<:int var(x) 1:int))
    (def a (+:int (+:int var($cse0) (>>:int var(x) 1:int)) (>>>:int var(x) 1:int)))
    (def q (+:int (+:int (//:int var(y) 2:int) (%:int var(y) 3:int)) (+:int var(x) 1:int)))
    (def c (+:int (+:int (if (==:bool var(b) false:bool) 1:int 2:int) (bitnot var(x))) var(x)))
    (+:int (-:int (+:int var(a) var(q)) var($cse0)) var(c)))
```

## Stream clamp SYM_MIN and tryRedirectDownward

```babble
# skip interpreter-lean: unsupported: 'enum', 'flagset', 'float', 'try', 'while', 'for'
def func = import("std/func")
def clampPipe = fn (n: int): int -> ( func.seq(0..<n).take(6).take(4).count() )
assert(clampPipe(10) == 4)
```

```hir
;; hir -O0 fn=clampPipe
fn clampPipe (n:int) -> int {pure unique}
  (call-method (call-method (call-method (call (overload-select #0 (export name(func).seq)) (range ..< 0:int var(n))).take 6:int).take 4:int).count)
```

```hir
;; hir -O1 fn=clampPipe
fn clampPipe (n:int) -> int {pure unique}
  (call-method (call-method (call-method (call (overload-select #0 (export name(func).seq)) (range ..< 0:int var(n))).take 6:int).take 4:int).count)
```

```hir
;; hir -O2 fn=clampPipe
fn clampPipe (n:int) -> int {nothrow unique}
  (block
    (def $seqCnt#0 6:int)
    (def $seqCnt#1 4:int)
    (def $seqCount#2 0:int)
    (for-range $seqEl#3 ..< 0:int var(n)
      (block
        (if (<=:bool var($seqCnt#0) 0:int) (break))
        (set $seqCnt#0 (-:int var($seqCnt#0) 1:int))
        (if (<=:bool var($seqCnt#1) 0:int) (break))
        (set $seqCnt#1 (-:int var($seqCnt#1) 1:int))
        (set $seqCount#2 (+:int var($seqCount#2) 1:int))))
    var($seqCount#2))
```

## Widened constants and effectful unary negation

```babble
# skip interpreter-lean: unsupported: 'enum', 'flagset', 'float', 'try', 'while', 'for'
def wideAndUnary = fn (x: int, b: any): double -> (
    def d: double = 2; def l: long = 3
    def u = -(if b is int then (b) else (x))
    d + double(l) + double(u)
)
assert(wideAndUnary(4, 1) == 4.0)
```

```hir
;; hir -O0 fn=wideAndUnary
fn wideAndUnary (x:int, b:obj) -> double {nothrow unique}
  (def d (widen[double] 2:int))
  (def l 3:long)
  (def u (neg (if (is var(b) int) (block (narrow.is[int] var(b))) (block var(x)))))
  (+:double (+:double var(d) (proven-convert[double] var(l))) (proven-convert[double] var(u)))
```

```hir
;; hir -O1 fn=wideAndUnary
fn wideAndUnary (x:int, b:obj) -> double {nothrow unique}
  (def u (neg (if (is var(b) int) (narrow.is[int] var(b)) var(x))))
  (+:double 5.0:double (proven-convert[double] var(u)))
```

```hir
;; hir -O2 fn=wideAndUnary
fn wideAndUnary (x:int, b:obj) -> double {nothrow unique}
  (def u (neg (if (is var(b) int) (narrow.is[int] var(b)) var(x))))
  (+:double 5.0:double (proven-convert[double] var(u)))
```

## Impure unary and mod unit extraction

```babble
# skip interpreter-lean: unsupported: 'enum', 'flagset', 'float', 'try', 'while', 'for'
def mayThrow = fn (x: int): int -> (
    def a = x + 1; def b = a + 1; def c = b + 1
    if c < 0 then (throw exception("neg")) else (x + 1)
)
export def useImpure = fn (k: int): int -> ( -(mayThrow(k)) + (mayThrow(k) % 1) )
assert(useImpure(3) == -4)
```

```hir
;; hir -O0 fn=useImpure
fn useImpure (k:int) -> int {pure unique}
  (+:int (neg (call-fn mayThrow var(k))) (%:int (call-fn mayThrow var(k)) 1:int))
```

```hir
;; hir -O1 fn=useImpure
fn useImpure (k:int) -> int {pure unique}
  (+:int (neg (block
        (def a#1 (+:int var(k) 1:int))
        (def b#1 (+:int var(a#1) 1:int))
        (def c#1 (+:int var(b#1) 1:int))
        (if (<:bool var(c#1) 0:int) (throw (jnew BabbleException "neg")) (+:int var(k) 1:int)))) (block
      (block
        (def a#2 (+:int var(k) 1:int))
        (def b#2 (+:int var(a#2) 1:int))
        (def c#2 (+:int var(b#2) 1:int))
        (if (<:bool var(c#2) 0:int) (throw (jnew BabbleException "neg")) (+:int var(k) 1:int)))
      0:int))
```

```hir
;; hir -O2 fn=useImpure
fn useImpure (k:int) -> int {pure unique}
  (block
    (def $cse0
      (block
        (def a (+:int var(k) 1:int))
        (def c (+:int var(k) 3:int))
        (if (<:bool var(c) 0:int) (throw (jnew BabbleException "neg")) var(a))))
    (neg var($cse0)))
```

## Helper ops min, max, abs, and deep redirect

```babble
# skip interpreter-lean: unsupported: 'enum', 'flagset', 'float', 'try', 'while', 'for'
def math = import("std/math")
def helperOps = fn (a: int, b: int, c: int): int -> (
    def x = a + 0
    math.min(x, b) + math.max(x, c) + math.abs(x - b)
)
assert(helperOps(3, 7, 1) == 10)
```

```hir
;; hir -O0 fn=helperOps
fn helperOps (a:int, b:int, c:int) -> int {nothrow unique}
  (def x (+:int var(a) 0:int))
  (+:int (+:int (call-fn std/math#min$0 var(x) var(b)) (call-fn std/math#max$0 var(x) var(c))) (call-fn std/math#abs$0 (-:int var(x) var(b))))
```

```hir
;; hir -O1 fn=helperOps
fn helperOps (a:int, b:int, c:int) -> int {nothrow unique}
  (def x#1 var(a))
  (+:int (+:int (jcall Math.min var(x#1) var(b)) (jcall Math.max var(x#1) var(c))) (block
      (def x#2 (-:int var(x#1) var(b)))
      (jcall Math.abs var(x#2))))
```

```hir
;; hir -O2 fn=helperOps
fn helperOps (a:int, b:int, c:int) -> int {nothrow unique}
  (+:int (+:int (jcall Math.min var(a) var(b)) (jcall Math.max var(a) var(c))) (block
      (def x (-:int var(a) var(b)))
      (jcall Math.abs var(x))))
```

## Float binary operations and VarAssign promotion

```babble
# skip interpreter-lean: unsupported: 'enum', 'flagset', 'float', 'try', 'while', 'for'
def fltAndVar = fn (f: float, a: int, b: int): float -> (
    def z1 = (f + 0.0f) + (f - 0.0f) + (f * 1.0f) + (f / 1.0f)
    var y = a + 0; y = a + b; def z2 = y + 1
    z1 + float(z2)
)
assert(fltAndVar(2.0f, 1, 3) == 13.0f)
```

```hir
;; hir -O0 fn=fltAndVar
fn fltAndVar (f:float, a:int, b:int) -> float {nothrow unique}
  (def z1 (+:float (+:float (+:float (+:float var(f) 0.0:float) (-:float var(f) 0.0:float)) (*:float var(f) 1.0:float)) (/:float var(f) 1.0:float)))
  (def y (+:int var(a) 0:int))
  (set y (+:int var(a) var(b)))
  (def z2 (+:int var(y) 1:int))
  (+:float var(z1) (proven-convert[float] var(z2)))
```

```hir
;; hir -O1 fn=fltAndVar
fn fltAndVar (f:float, a:int, b:int) -> float {nothrow unique}
  (def z1 (+:float (+:float (+:float (+:float var(f) 0.0:float) (-:float var(f) 0.0:float)) (*:float var(f) 1.0:float)) (/:float var(f) 1.0:float)))
  (set y (+:int var(a) var(b)))
  (def z2 (+:int var(y) 1:int))
  (+:float var(z1) (proven-convert[float] var(z2)))
```

```hir
;; hir -O2 fn=fltAndVar
fn fltAndVar (f:float, a:int, b:int) -> float {nothrow unique}
  (def z1 (+:float (+:float (+:float (+:float var(f) 0.0:float) (-:float var(f) 0.0:float)) (*:float var(f) 1.0:float)) (/:float var(f) 1.0:float)))
  (set y (+:int var(a) var(b)))
  (def z2 (+:int var(y) 1:int))
  (+:float var(z1) (proven-convert[float] var(z2)))
```

## CanSwapOperands read vs throwing vs mutating array

```babble
# skip interpreter-lean: unsupported: 'enum', 'flagset', 'float', 'try', 'while', 'for'
def mThrow = fn (x: int): int -> (
    def a = x + 1; def b = a + 1; def c = b + 1
    if c < 0 then (throw exception("neg")) else (x + 1)
)
def mutA = fn (a: mut array of int): int -> ( a.set(0, a.at(0) + 1); a.at(0) )
def swapTest = fn (a: mut array of int, x: int): int -> ( (a.at(0) + mThrow(x)) + (a.at(0) + mutA(a)) )
assert(swapTest((array of int).of(5), 2) == 19)
```

```hir
;; hir -O0 fn=swapTest
fn swapTest (a:obj, x:int) -> int {unique}
  (+:int (+:int (array-op GET var(a) 0:int) (call-fn mThrow var(x))) (+:int (array-op GET var(a) 0:int) (call-fn mutA var(a))))
```

```hir
;; hir -O1 fn=swapTest
fn swapTest (a:obj, x:int) -> int {unique}
  (+:int (+:int (array-op GET var(a#1) 0:int) (block
        (def a#2 (+:int var(x) 1:int))
        (def b (+:int var(a#2) 1:int))
        (def c (+:int var(b) 1:int))
        (if (<:bool var(c) 0:int) (throw (jnew BabbleException "neg")) (+:int var(x) 1:int)))) (+:int (array-op GET var(a#1) 0:int) (block
        (array-op SET var(a#1) 0:int (+:int (array-op GET var(a#1) 0:int) 1:int))
        (array-op GET var(a#1) 0:int))))
```

```hir
;; hir -O2 fn=swapTest
fn swapTest (a:obj, x:int) -> int {unique}
  (block
    (def $cse0 (array-op GET var(a#1) 0:int))
    (+:int (+:int (+:int var($cse0) (block
            (def a#2 (+:int var(x) 1:int))
            (def c (+:int var(x) 3:int))
            (if (<:bool var(c) 0:int) (throw (jnew BabbleException "neg")) var(a#2)))) var($cse0)) (block
        (array-op SET var(a#1) 0:int (+:int (array-op GET var(a#1) 0:int) 1:int))
        (array-op GET var(a#1) 0:int))))
```

## ConversionRules boxed narrow, nested widen chain, and float16 conversion

```babble
# skip interpreter-lean: unsupported: 'enum', 'flagset', 'float', 'try', 'while', 'for'
def convChains = fn (x: any, b: byte, c: bool, h: float16, f: float): double -> (
    def n: any = if x is int then ( if x > 0 then (x) else (0) ) else (0)
    def s: short = b
    def l: long = if c then (s) else (short(1))
    def d = double(float(h)) + double(f + 1)
    double(l) + d + (if n is int then (double(n)) else (0.0))
)
assert(convChains(3, byte(2), true, float16(1.0), 2.0f) == 9.0)
```

```hir
;; hir -O0 fn=convChains
fn convChains (x:obj, b:byte, c:bool, h:float16, f:float) -> double {pure unique}
  (def n (if (is var(x) int) (block (if (>:bool (narrow.is[int] var(x)) 0:int) (box (block (narrow.is[int] var(x)))) (box (block 0:int)))) (box (block 0:int))))
  (def s (widen[short] var(b)))
  (def l (if var(c) (widen[long] (block var(s))) (widen[long] (block (convert.checked[short] 1:int)))))
  (def d (+:double (proven-convert[double] (proven-convert[float] var(h))) (proven-convert[double] (+:float var(f) (convert[float] 1:int)))))
  (+:double (+:double (proven-convert[double] var(l)) var(d)) (if (is var(n) int) (block (proven-convert[double] (narrow.is[int] var(n)))) (block 0.0:double)))
```

```hir
;; hir -O1 fn=convChains
fn convChains (x:obj, b:byte, c:bool, h:float16, f:float) -> double {pure unique}
  (def n (if (is var(x) int) (if (>:bool (narrow.is[int] var(x)) 0:int) (box (narrow.is[int] var(x))) (box 0:int)) (box 0:int)))
  (def s (widen[short] var(b)))
  (def l (if var(c) (widen[long] var(s)) 1:long))
  (def d (+:double (proven-convert[double] (proven-convert[float] var(h))) (proven-convert[double] (+:float var(f) 1.0:float))))
  (+:double (+:double (proven-convert[double] var(l)) var(d)) (if (is var(n) int) (proven-convert[double] (narrow.is[int] var(n))) 0.0:double))
```

```hir
;; hir -O2 fn=convChains
fn convChains (x:obj, b:byte, c:bool, h:float16, f:float) -> double {pure unique}
  (def n (if (is var(x) int) (if (>:bool (narrow.is[int] var(x)) 0:int) (narrow.is[int] var(x)) (box 0:int)) (box 0:int)))
  (def l (if var(c) (widen[long] var(b)) 1:long))
  (def d (+:double (convert[double] var(h)) (proven-convert[double] (+:float var(f) 1.0:float))))
  (+:double (+:double (proven-convert[double] var(l)) var(d)) (if (is var(n) int) (proven-convert[double] (narrow.is[int] var(n))) 0.0:double))
```

## VisitNarrow, visitNonNull widened, and mixed binary float

```babble
# skip interpreter-lean: unsupported: 'enum', 'flagset', 'float', 'try', 'while', 'for'
def narrowNonNull = fn (p: byte?, f: float, c: bool): double -> (
    def ss = if c then ("ab") else ("cd")
    def sn: string? = ss
    def n1 = if sn != null then (sn.length()) else (0)
    def w: int = p!; def fd: double = f + 1.5f
    double(n1 + w) + fd
)
assert(narrowNonNull(byte(3), 2.5f, true) == 9.0)
```

```hir
;; hir -O0 fn=narrowNonNull
fn narrowNonNull (p:obj, f:float, c:bool) -> double {pure unique}
  (def ss (if var(c) (block "ab") (block "cd")))
  (def sn var(ss))
  (def n1 (if (!=:bool var(sn) null) (block (jcall String.length (narrow.nonnull var(sn)))) (block 0:int)))
  (def w (widen[int] (nonnull var(p))))
  (def fd (widen[double] (+:float var(f) 1.5:float)))
  (+:double (proven-convert[double] (+:int var(n1) var(w))) var(fd))
```

```hir
;; hir -O1 fn=narrowNonNull
fn narrowNonNull (p:obj, f:float, c:bool) -> double {pure unique}
  (def ss (if var(c) "ab" "cd"))
  (def sn var(ss))
  (def n1 (if (!=:bool var(sn) null) (jcall String.length (narrow.nonnull var(sn))) 0:int))
  (def w (widen[int] (nonnull var(p))))
  (def fd (widen[double] (+:float var(f) 1.5:float)))
  (+:double (proven-convert[double] (+:int var(n1) var(w))) var(fd))
```

```hir
;; hir -O2 fn=narrowNonNull
fn narrowNonNull (p:obj, f:float, c:bool) -> double {pure unique}
  (def ss (if var(c) "ab" "cd"))
  (def sn var(ss))
  (def n1 (if (!=:bool var(ss) null) (jcall String.length (narrow.nonnull var(sn))) 0:int))
  (def w (widen[int] (nonnull var(p))))
  (def fd (widen[double] (+:float var(f) 1.5:float)))
  (+:double (proven-convert[double] (+:int var(n1) var(w))) var(fd))
```

## IsSafeHelperOp call rules, elaborateNode depth cap, and non-droppable redirect

```babble
# skip interpreter-lean: unsupported: 'enum', 'flagset', 'float', 'try', 'while', 'for'
def math = import("std/math")
def deepAlg = fn (d: int, x: int, y: int): int -> (
    def a = (10 // d) + x; def b = (10 // d) + x
    def m = math.min(math.min(x, y), x) + math.max(math.max(x, y), y) + math.abs(math.abs(x))
    def r = ((((((((((((((((x + 0) + 0) + 0) + 0) + 0) + 0) + 0) + 0) + 0) + 0) + 0) + 0) + 0) + 0) + 0) + 0)
    (a - b) + m + r
)
assert(deepAlg(2, -3, 5) == 2)
```

```hir
;; hir -O0 fn=deepAlg
fn deepAlg (d:int, x:int, y:int) -> int {pure unique}
  (def a (+:int (//:int 10:int var(d)) var(x)))
  (def b (+:int (//:int 10:int var(d)) var(x)))
  (def m (+:int (+:int (call-fn std/math#min$0 (call-fn std/math#min$0 var(x) var(y)) var(x)) (call-fn std/math#max$0 (call-fn std/math#max$0 var(x) var(y)) var(y))) (call-fn std/math#abs$0 (call-fn std/math#abs$0 var(x)))))
  (def r (+:int (+:int (+:int (+:int (+:int (+:int (+:int (+:int (+:int (+:int (+:int (+:int (+:int (+:int (+:int (+:int var(x) 0:int) 0:int) 0:int) 0:int) 0:int) 0:int) 0:int) 0:int) 0:int) 0:int) 0:int) 0:int) 0:int) 0:int) 0:int) 0:int))
  (+:int (+:int (-:int var(a) var(b)) var(m)) var(r))
```

```hir
;; hir -O1 fn=deepAlg
fn deepAlg (d:int, x:int, y:int) -> int {pure unique}
  (def a (+:int (//:int 10:int var(d)) var(x)))
  (def b (+:int (//:int 10:int var(d)) var(x)))
  (def m (+:int (+:int (jcall Math.min (jcall Math.min var(x) var(y)) var(x)) (jcall Math.max (jcall Math.max var(x) var(y)) var(y))) (jcall Math.abs var(x))))
  (def r var(x))
  (+:int (+:int (-:int var(a) var(b)) var(m)) var(r))
```

```hir
;; hir -O2 fn=deepAlg
fn deepAlg (d:int, x:int, y:int) -> int {pure unique}
  (+:int (//:int 10:int var(d)) var(x))
  (def m (+:int (+:int (jcall Math.min (jcall Math.min var(x) var(y)) var(x)) (jcall Math.max (jcall Math.max var(x) var(y)) var(y))) (jcall Math.abs var(x))))
  (+:int var(m) var(x))
```

## Math min, max, and associative call rules

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: unsupported: 'enum', 'flagset', 'float', 'try', 'while', 'for'
def assocAdd = fn associative (a: int, b: int): int -> ( a + b )
def mathAssoc = fn (x: int, y: int, z: int): int -> (
    def m1 = java.lang.Math.min(java.lang.Math.min(x, y), z)
    def m2 = java.lang.Math.max(java.lang.Math.max(x, y), z)
    m1 + m2 + assocAdd(assocAdd(x, y), z) + assocAdd(x, assocAdd(y, z))
)
assert(mathAssoc(1, 5, 3) == 24)
```

```hir
;; hir -O0 fn=mathAssoc
fn mathAssoc (x:int, y:int, z:int) -> int {nothrow unique}
  (def m1 (jcall Math.min (jcall Math.min var(x) var(y)) var(z)))
  (def m2 (jcall Math.max (jcall Math.max var(x) var(y)) var(z)))
  (+:int (+:int (+:int var(m1) var(m2)) (call-fn assocAdd (call-fn assocAdd var(x) var(y)) var(z))) (call-fn assocAdd var(x) (call-fn assocAdd var(y) var(z))))
```

```hir
;; hir -O1 fn=mathAssoc
fn mathAssoc (x:int, y:int, z:int) -> int {nothrow unique}
  (def m1 (jcall Math.min (jcall Math.min var(x) var(y)) var(z)))
  (def m2 (jcall Math.max (jcall Math.max var(x) var(y)) var(z)))
  (+:int (+:int (+:int var(m1) var(m2)) (block
        (def a (+:int var(x) var(y)))
        (+:int var(a) var(z)))) (block
      (def b (+:int var(y) var(z)))
      (+:int var(x) var(b))))
```

```hir
;; hir -O2 fn=mathAssoc
fn mathAssoc (x:int, y:int, z:int) -> int {nothrow unique}
  (def m1 (jcall Math.min (jcall Math.min var(x) var(y)) var(z)))
  (def m2 (jcall Math.max (jcall Math.max var(x) var(y)) var(z)))
  (+:int (+:int (+:int var(m1) var(m2)) (block
        (def a (+:int var(x) var(y)))
        (+:int var(a) var(z)))) (block
      (def b (+:int var(y) var(z)))
      (+:int var(x) var(b))))
```

## VisitNarrow widened, captured boxed, and repeat nonNull

```babble
# skip interpreter-lean: unsupported: 'enum', 'flagset', 'float', 'try', 'while', 'for'
def narrowCases1 = fn (p: byte?, a: any, c: bool): int -> (
    var b: any = 4; if not c then (b = 5); def _ = fn (): any -> (b)
    def bv = if b is int then (b + 1) else (0)
    def w: int = if a is byte then (a) else (0)
    bv + w + int((p!) + (p!))
)
assert(narrowCases1(byte(3), byte(7), true) == 18)
```

```hir
;; hir -O0 fn=narrowCases1
fn narrowCases1 (p:obj, a:obj, c:bool) -> int {pure unique}
  (def b (box 4:int))
  (if (not var(c)) (box (block (set b (box 5:int)))))
  (def _ (fn-ref _))
  (def bv (if (is var(b) int) (block (+:int var(b) 1:int)) (block 0:int)))
  (def w (if (is var(a) byte) (widen[int] (block (narrow.is[byte] var(a)))) (block 0:int)))
  (+:int (+:int var(bv) var(w)) (proven-convert[int] (+:int (convert[int] (nonnull var(p))) (convert[int] (nonnull var(p))))))
```

```hir
;; hir -O1 fn=narrowCases1
fn narrowCases1 (p:obj, a:obj, c:bool) -> int {pure unique}
  (def b (box 4:int))
  (if (not var(c)) (box (set b (box 5:int))))
  (def bv (if (is var(b) int) (+:int var(b) 1:int) 0:int))
  (def w (if (is var(a) byte) (widen[int] (narrow.is[byte] var(a))) 0:int))
  (+:int (+:int var(bv) var(w)) (+:int (convert[int] (nonnull var(p))) (convert[int] (nonnull var(p)))))
```

```hir
;; hir -O2 fn=narrowCases1
fn narrowCases1 (p:obj, a:obj, c:bool) -> int {pure unique}
  (def b (box 4:int))
  (if (not var(c)) (box (set b (box 5:int))))
  (def bv (if (is var(b) int) (+:int var(b) 1:int) 0:int))
  (def w (if (is var(a) byte) (widen[int] (narrow.is[byte] var(a))) 0:int))
  (+:int (+:int var(bv) var(w)) (+:int (convert[int] (nonnull var(p))) (convert[int] (nonnull var(p)))))
```

## VisitNarrow throwing bounds and aliased int narrow

```babble
# skip interpreter-lean: unsupported: 'enum', 'flagset', 'float', 'try', 'while', 'for'
def narrowCases2 = fn (d: int, a: any, c: bool): int -> (
    def t = if d != 0 then (10 // d) else (0)
    def x = if a is int then (a + a) else (0)
    def k = if c and t > 0 then (t) else (1)
    x + k
)
assert(narrowCases2(2, 7, true) == 19)
```

```hir
;; hir -O0 fn=narrowCases2
fn narrowCases2 (d:int, a:obj, c:bool) -> int {nothrow unique}
  (def t (if (!=:bool var(d) 0:int) (block (//:int 10:int var(d))) (block 0:int)))
  (def x (if (is var(a) int) (block (+:int (narrow.is[int] var(a)) (narrow.is[int] var(a)))) (block 0:int)))
  (def k (if (and var(c) (>:bool var(t) 0:int)) (block var(t)) (block 1:int)))
  (+:int var(x) var(k))
```

```hir
;; hir -O1 fn=narrowCases2
fn narrowCases2 (d:int, a:obj, c:bool) -> int {nothrow unique}
  (def t (if (!=:bool var(d) 0:int) (//:int 10:int var(d)) 0:int))
  (def x (if (is var(a) int) (+:int (narrow.is[int] var(a)) (narrow.is[int] var(a))) 0:int))
  (def k (if (and var(c) (>:bool var(t) 0:int)) var(t) 1:int))
  (+:int var(x) var(k))
```

```hir
;; hir -O2 fn=narrowCases2
fn narrowCases2 (d:int, a:obj, c:bool) -> int {nothrow unique}
  (def t (if (!=:bool var(d) 0:int) (//:int 10:int var(d)) 0:int))
  (def x (if (is var(a) int) (+:int (narrow.is[int] var(a)) (narrow.is[int] var(a))) 0:int))
  (def k (if (and var(c) (>:bool var(t) 0:int)) var(t) 1:int))
  (+:int var(x) var(k))
```

## PipelineRules takeWhile and dropWhile bounds helpers

```babble
# skip interpreter-lean: unsupported: 'enum', 'flagset', 'float', 'try', 'while', 'for'
def func = import("std/func")
def pipeTakeDrop = fn (n: int, k: int): int -> (
    def a = func.seq(0..<n).takeWhile(fn (x: int): bool -> (x < k)).count()
    def b = func.seq(0..n).dropWhile(fn (x: int): bool -> (x <= 1)).takeWhile(fn (x: int): bool -> (x <= k)).count()
    a + b
)
assert(pipeTakeDrop(10, 4) == 7)
```

```hir
;; hir -O0 fn=pipeTakeDrop
fn pipeTakeDrop (n:int, k:int) -> int {pure unique}
  (def a (call-method (call-method (call (overload-select #0 (export name(func).seq)) (range ..< 0:int var(n))).takeWhile (fn-ref <anon#0>)).count))
  (def b (call-method (call-method (call-method (call (overload-select #0 (export name(func).seq)) (range .. 0:int var(n))).dropWhile (fn-ref <anon#1>)).takeWhile (fn-ref <anon#2>)).count))
  (+:int var(a) var(b))
```

```hir
;; hir -O1 fn=pipeTakeDrop
fn pipeTakeDrop (n:int, k:int) -> int {pure unique}
  (def a (call-method (call-method (call (overload-select #0 (export name(func).seq)) (range ..< 0:int var(n))).takeWhile (fn-ref <anon#0>)).count))
  (def b (call-method (call-method (call-method (call (overload-select #0 (export name(func).seq)) (range .. 0:int var(n))).dropWhile (fn-ref <anon#1>)).takeWhile (fn-ref <anon#2>)).count))
  (+:int var(a) var(b))
```

```hir
;; hir -O2 fn=pipeTakeDrop
fn pipeTakeDrop (n:int, k:int) -> int {pure unique}
  (def a (call-method (call-method (call (overload-select #0 (export name(func).seq)) (range ..< 0:int var(n))).takeWhile (fn-ref <anon#0>)).count))
  (def b (call-method (call-method (call-method (call (overload-select #0 (export name(func).seq)) (range .. 0:int var(n))).dropWhile (fn-ref <anon#1>)).takeWhile (fn-ref <anon#2>)).count))
  (+:int var(a) var(b))
```
