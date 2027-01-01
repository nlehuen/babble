# AEGraph Extractor Plan Selection, CSE, and Materialization

References: BIP027, BIP057, BIP096-I1, AeGraphExtractor

## AeGraphExtractor EnumConstPlan, widening, and string concatenation

```babble
# skip interpreter-lean: unsupported: 'enum', 'try', 'for'
def Tag = enum ( def First; def Second )
def aeExtract = fn (s: string, x: int): string -> (
    def t1 = Tag.First; def t2 = Tag.First
    def w = (x + 2) * 1
    def msg = ("pre:" + s) + (":end")
    if t1 == t2 then (msg + string(w)) else ("")
)
assert(aeExtract("hi", 3) == "pre:hi:end5")
```

```hir
;; hir -O0 fn=aeExtract
fn aeExtract (s:obj, x:int) -> obj {nothrow unique}
  (def t1 (enum-const Tag.First#0))
  (def t2 (enum-const Tag.First#0))
  (def w (*:int (+:int var(x) 2:int) 1:int))
  (def msg (+:obj (+:obj "pre:" var(s)) ":end"))
  (if (==:bool var(t1) var(t2)) (block (+:obj var(msg) (call name(string) var(w)))) (block ""))
```

```hir
;; hir -O1 fn=aeExtract
fn aeExtract (s:obj, x:int) -> obj {nothrow unique}
  (def w (+:int var(x) 2:int))
  (def msg (+:obj (+:obj "pre:" var(s)) ":end"))
  (+:obj var(msg) (call name(string) var(w)))
```

```hir
;; hir -O2 fn=aeExtract
fn aeExtract (s:obj, x:int) -> obj {nothrow unique}
  (def w (+:int var(x) 2:int))
  (def msg (+:obj (+:obj "pre:" var(s)) ":end"))
  (+:obj var(msg) (call name(string) var(w)))
```

## AeGraphExtractor materialize NOT, BIT_NOT, and CONVERT CSE

```babble
# skip interpreter-lean: unsupported: 'enum', 'try', 'for'
def cseMat = fn (x: int, f: bool): long -> (
    def nb1 = not f; def nb2 = not f
    def bn1 = ~(x + 1); def bn2 = ~(1 + x)
    def c1 = long(x + 2); def c2 = long(2 + x)
    c1 + c2 + long(bn1 + bn2) + (if nb1 and nb2 then (1L) else (0L))
)
assert(cseMat(3, false) == 1L)
```

```hir
;; hir -O0 fn=cseMat
fn cseMat (x:int, f:bool) -> long {nothrow unique}
  (def nb1 (not var(f)))
  (def nb2 (not var(f)))
  (def bn1 (bitnot (+:int var(x) 1:int)))
  (def bn2 (bitnot (+:int 1:int var(x))))
  (def c1 (proven-convert[long] (+:int var(x) 2:int)))
  (def c2 (proven-convert[long] (+:int 2:int var(x))))
  (+:long (+:long (+:long var(c1) var(c2)) (proven-convert[long] (+:int var(bn1) var(bn2)))) (if (and var(nb1) var(nb2)) (block 1:long) (block 0:long)))
```

```hir
;; hir -O1 fn=cseMat
fn cseMat (x:int, f:bool) -> long {nothrow unique}
  (def nb1 (not var(f)))
  (def nb2 (not var(f)))
  (def bn1 (bitnot (+:int var(x) 1:int)))
  (def bn2 (bitnot (+:int var(x) 1:int)))
  (def c1 (proven-convert[long] (+:int var(x) 2:int)))
  (def c2 (proven-convert[long] (+:int var(x) 2:int)))
  (+:long (+:long (+:long var(c1) var(c2)) (proven-convert[long] (+:int var(bn1) var(bn2)))) (if (and var(nb1) var(nb2)) 1:long 0:long))
```

```hir
;; hir -O2 fn=cseMat
fn cseMat (x:int, f:bool) -> long {nothrow unique}
  (def nb1 (not var(f)))
  (def bn1 (bitnot (+:int var(x) 1:int)))
  (def c1 (proven-convert[long] (+:int var(x) 2:int)))
  (+:long (+:long (+:long var(c1) var(c1)) (proven-convert[long] (+:int var(bn1) var(bn1)))) (if (and var(nb1) var(nb1)) 1:long 0:long))
```

## AeGraphExtractor materialize unary, compare, shift, and convert

```babble
# skip interpreter-lean: unsupported: 'enum', 'try', 'for'
def matAll1 = fn (a: int, b: int): long -> (
    def u = -(a + 0) + ~(a + 0)
    def c = (if (a + 0) < b then (1) else (0)) + (if (a + 0) <= b then (2) else (0)) + (if (a + 0) > b then (4) else (0)) + (if (a + 0) >= b then (8) else (0))
    def s = ((a + 0) << 1) + ((a + 0) >> 1) + ((a + 0) >>> 1)
    long(a + 0) + long(u + c + s)
)
assert(matAll1(8, 8) == 25L)
```

```hir
;; hir -O0 fn=matAll1
fn matAll1 (a:int, b:int) -> long {nothrow unique}
  (def u (+:int (neg (+:int var(a) 0:int)) (bitnot (+:int var(a) 0:int))))
  (def c (+:int (+:int (+:int (if (<:bool (+:int var(a) 0:int) var(b)) (block 1:int) (block 0:int)) (if (<=:bool (+:int var(a) 0:int) var(b)) (block 2:int) (block 0:int))) (if (>:bool (+:int var(a) 0:int) var(b)) (block 4:int) (block 0:int))) (if (>=:bool (+:int var(a) 0:int) var(b)) (block 8:int) (block 0:int))))
  (def s (+:int (+:int (<<:int (+:int var(a) 0:int) 1:int) (>>:int (+:int var(a) 0:int) 1:int)) (>>>:int (+:int var(a) 0:int) 1:int)))
  (+:long (proven-convert[long] (+:int var(a) 0:int)) (proven-convert[long] (+:int (+:int var(u) var(c)) var(s))))
```

```hir
;; hir -O1 fn=matAll1
fn matAll1 (a:int, b:int) -> long {nothrow unique}
  (def u (-:int (bitnot var(a)) var(a)))
  (def c (+:int (+:int (+:int (if (<:bool var(a) var(b)) 1:int 0:int) (if (<=:bool var(a) var(b)) 2:int 0:int)) (if (>:bool var(a) var(b)) 4:int 0:int)) (if (>=:bool var(a) var(b)) 8:int 0:int)))
  (def s (+:int (+:int (<<:int var(a) 1:int) (>>:int var(a) 1:int)) (>>>:int var(a) 1:int)))
  (+:long (proven-convert[long] var(a)) (proven-convert[long] (+:int (+:int var(u) var(c)) var(s))))
```

```hir
;; hir -O2 fn=matAll1
fn matAll1 (a:int, b:int) -> long {nothrow unique}
  (def u (-:int (bitnot var(a)) var(a)))
  (def c (+:int (+:int (+:int (if (<:bool var(a) var(b)) 1:int 0:int) (if (<=:bool var(a) var(b)) 2:int 0:int)) (if (>:bool var(a) var(b)) 4:int 0:int)) (if (>=:bool var(a) var(b)) 8:int 0:int)))
  (def s (+:int (+:int (<<:int var(a) 1:int) (>>:int var(a) 1:int)) (>>>:int var(a) 1:int)))
  (+:long (proven-convert[long] var(a)) (proven-convert[long] (+:int (+:int var(u) var(c)) var(s))))
```

## AeGraphExtractor materialize div, mod, eq, neq, call, and strAdd

```babble
# skip interpreter-lean: unsupported: 'enum', 'try', 'for'
def matAll2 = fn (a: int, d: int(> 0), s: string): long -> (
    def q = ((a + 0) // d) + ((a + 0) % d)
    def e = (if (a + 0) == d then (1) else (0)) + (if (a + 0) != d then (2) else (0))
    def t = (s + "") + "!"
    long(a + 0) + long(q + e + t.length() + (s + "").length())
)
assert(matAll2(7, 3, "hi") == 17L)
```

```hir
;; hir -O0 fn=matAll2
fn matAll2 (a:int, d:int, s:obj) -> long {nothrow unique}
  (def q (+:int (//:int (+:int var(a) 0:int) var(d)) (%:int (+:int var(a) 0:int) var(d))))
  (def e (+:int (if (==:bool (+:int var(a) 0:int) var(d)) (block 1:int) (block 0:int)) (if (!=:bool (+:int var(a) 0:int) var(d)) (block 2:int) (block 0:int))))
  (def t (+:obj (+:obj var(s) "") "!"))
  (+:long (proven-convert[long] (+:int var(a) 0:int)) (proven-convert[long] (+:int (+:int (+:int var(q) var(e)) (jcall String.length var(t))) (jcall String.length (+:obj var(s) "")))))
```

```hir
;; hir -O1 fn=matAll2
fn matAll2 (a:int, d:int, s:obj) -> long {nothrow unique}
  (def q (+:int (//:int var(a) var(d)) (%:int var(a) var(d))))
  (def e (+:int (if (==:bool var(a) var(d)) 1:int 0:int) (if (!=:bool var(a) var(d)) 2:int 0:int)))
  (def t (+:obj var(s) "!"))
  (+:long (proven-convert[long] var(a)) (proven-convert[long] (+:int (+:int (+:int var(q) var(e)) (jcall String.length var(t))) (jcall String.length (+:obj var(s) "")))))
```

```hir
;; hir -O2 fn=matAll2
fn matAll2 (a:int, d:int, s:obj) -> long {nothrow unique}
  (def q (+:int (//:int var(a) var(d)) (%:int var(a) var(d))))
  (def e (+:int (if (==:bool var(a) var(d)) 1:int 0:int) (if (!=:bool var(a) var(d)) 2:int 0:int)))
  (block
    (def $cse0 (+:obj var(s) ""))
    (def t (+:obj var(s) "!"))
    (+:long (proven-convert[long] var(a)) (proven-convert[long] (+:int (+:int (+:int var(q) var(e)) (jcall String.length var(t))) (jcall String.length var($cse0))))))
```

## ConstRightFlip, NamePlan, and captured VarPlan

```babble
# skip interpreter-lean: unsupported: 'enum', 'try', 'for'
def mkRt = fn (x: int): int -> ( if x > 0 then (x + 1) else (0) )
def rtGlob = mkRt(4)
def runFlip = fn (x: int, y: long, d: double): double -> (
    def cap = x + 1; var cellV = x + 2; def f = fn (): int -> ( cellV += 1; cap + cellV )
    double((2 * x) + int(2L * y) + rtGlob + cap + cellV + f()) + (2.0 * d)
)
assert(runFlip(3, 4L, 1.5) == 41.0)
```

```hir
;; hir -O0 fn=runFlip
fn runFlip (x:int, y:long, d:double) -> double {pure unique}
  (def cap (+:int var(x) 1:int))
  (def cellV (+:int var(x) 2:int))
  (def f (fn-ref f))
  (+:double (proven-convert[double] (+:int (+:int (+:int (+:int (+:int (*:int 2:int var(x)) (convert.checked[int] (*:long 2:long var(y)))) name(rtGlob)) var(cap)) var(cellV)) (call-fn f))) (*:double 2.0:double var(d)))
```

```hir
;; hir -O1 fn=runFlip
fn runFlip (x:int, y:long, d:double) -> double {pure unique}
  (def cap (+:int var(x) 1:int))
  (def cellV (+:int var(x) 2:int))
  (def f (fn-ref f))
  (+:double (proven-convert[double] (+:int (+:int (+:int (+:int (+:int (*:int var(x) 2:int) (convert.checked[int] (*:long var(y) 2:long))) 5:int) var(cap)) var(cellV)) (call-fn f))) (*:double 2.0:double var(d)))
```

```hir
;; hir -O2 fn=runFlip
fn runFlip (x:int, y:long, d:double) -> double {pure unique}
  (def cap (+:int var(x) 1:int))
  (def cellV (+:int var(x) 2:int))
  (def f (fn-ref f))
  (+:double (proven-convert[double] (+:int (+:int (+:int (+:int (+:int (*:int var(x) 2:int) (convert.checked[int] (*:long var(y) 2:long))) 5:int) var(cap)) var(cellV)) (call-fn f))) (*:double 2.0:double var(d)))
```

## EnumConstPlan and ThisPlan extraction

```babble
def Tag = enum ( def A; def B )
def Box = class (v0: int) (
    def v = v0
    def selfTag = fn (): Tag -> ( Tag.A )
    def selfBox = fn (): Box -> ( this )
)
def goBox = fn (b: Box): int -> ( if b.selfTag() == Tag.A then (b.selfBox().v) else (0) )
assert(goBox(Box(1)) == 1)
```

```hir
;; hir -O0 fn=goBox
fn goBox (b:obj) -> int {nothrow unique}
  (if (==:bool (call-method var(b).selfTag) (enum-const Tag.A#0)) (block (get-field (call-method var(b).selfBox).v)) (block 0:int))
```

```hir
;; hir -O1 fn=goBox
fn goBox (b:obj) -> int {nothrow unique}
  (get-field var(b).v)
```

```hir
;; hir -O2 fn=goBox
fn goBox (b:obj) -> int {nothrow unique}
  (get-field var(b).v)
```

## PlanBest checked SubExpr and widened reconstructible nodes

```babble
# skip interpreter-lean: unsupported: 'enum', 'try', 'for'
def idPos = fn (x: int): int(> 0) -> ( def r = if x > 0 then (x) else (1); try (r) finally () )
def planNum = fn (x: int): int -> (
    def v: byte = byte(x)
    def a: int = if x > 0 then (v) else (byte(1))
    def b: int = if x > 0 then (v) else (byte(1))
    a + b + idPos(x + 1) + idPos(x + 1)
)
assert(planNum(3) == 14)
```

```hir
;; hir -O0 fn=planNum
fn planNum (x:int) -> int {pure unique}
  (def v (convert.checked[byte] var(x)))
  (def a (if (>:bool var(x) 0:int) (widen[int] (block var(v))) (widen[int] (block (convert.checked[byte] 1:int)))))
  (def b (if (>:bool var(x) 0:int) (widen[int] (block var(v))) (widen[int] (block (convert.checked[byte] 1:int)))))
  (+:int (+:int (+:int var(a) var(b)) (call-fn idPos (+:int var(x) 1:int))) (call-fn idPos (+:int var(x) 1:int)))
```

```hir
;; hir -O1 fn=planNum
fn planNum (x:int) -> int {pure unique}
  (def v (convert.checked[byte] var(x#1)))
  (def a (if (>:bool var(x#1) 0:int) (widen[int] var(v)) 1:int))
  (def b (if (>:bool var(x#1) 0:int) (widen[int] var(v)) 1:int))
  (+:int (+:int (+:int var(a) var(b)) (block
        (def x#2 (+:int var(x#1) 1:int))
        (def r#1 (if (>:bool var(x#2) 0:int) var(x#2) 1:int))
        var(r#1))) (block
      (def x#3 (+:int var(x#1) 1:int))
      (def r#2 (if (>:bool var(x#3) 0:int) var(x#3) 1:int))
      var(r#2)))
```

```hir
;; hir -O2 fn=planNum
fn planNum (x:int) -> int {pure unique}
  (def v (convert.checked[byte] var(x#1)))
  (block
    (def $cse0 (>:bool var(x#1) 0:int))
    (def a (if var($cse0) (widen[int] var(v)) 1:int))
    (def b (if var($cse0) (widen[int] var(v)) 1:int))
    (def $cse1
      (block
        (def x#2 (+:int var(x#1) 1:int))
        (def r (if (>:bool var(x#2) 0:int) var(x#2) 1:int))
        var(r)))
    (+:int var($cse1) (+:int (+:int var(a) var(b)) var($cse1))))
```

## PlanBest string call CSE materialization

```babble
# skip interpreter-lean: unsupported: 'enum', 'try', 'for'
def idS = fn (s: string): string -> ( try (s) finally () )
def planStr = fn (s: string): int -> ( (idS(s + "!") + idS(s + "!")).length() )
assert(planStr("hi") == 6)
```

```hir
;; hir -O0 fn=planStr
fn planStr (s:obj) -> int {nothrow unique}
  (jcall String.length (+:obj (call-fn idS (+:obj var(s) "!")) (call-fn idS (+:obj var(s) "!"))))
```

```hir
;; hir -O1 fn=planStr
fn planStr (s:obj) -> int {nothrow unique}
  (jcall String.length (+:obj (block
        (def s#2 (+:obj var(s#1) "!"))
        var(s#2)) (block
        (def s#3 (+:obj var(s#1) "!"))
        var(s#3))))
```

```hir
;; hir -O2 fn=planStr
fn planStr (s:obj) -> int {nothrow unique}
  (block
    (def $cse0
      (block
        (def s#2 (+:obj var(s#1) "!"))
        var(s#2)))
    (jcall String.length (+:obj var($cse0) var($cse0))))
```

## Captured dominating var, NamePlan, and memo reuse

```babble
def mkBase = fn (x: int): int -> ( if x > 0 then (x + 1) else (1) )
def topVal = mkBase(3)
def capAndName = fn (x: int): int -> (
    var cv = x + 1; def inc = fn (): int -> (cv += 1; cv); def w = cv
    def a = topVal + 0; def d = ((x + 2) * 3) + ((x + 2) * 3)
    (w + 0) + a + topVal + d + inc()
)
assert(capAndName(2) == 39)
```

```hir
;; hir -O0 fn=capAndName
fn capAndName (x:int) -> int {nothrow unique}
  (def cv (+:int var(x) 1:int))
  (def inc (fn-ref inc))
  (def w var(cv))
  (def a (+:int name(topVal) 0:int))
  (def d (+:int (*:int (+:int var(x) 2:int) 3:int) (*:int (+:int var(x) 2:int) 3:int)))
  (+:int (+:int (+:int (+:int (+:int var(w) 0:int) var(a)) name(topVal)) var(d)) (call-fn inc))
```

```hir
;; hir -O1 fn=capAndName
fn capAndName (x:int) -> int {nothrow unique}
  (def cv (+:int var(x) 1:int))
  (def inc (fn-ref inc))
  (def w var(cv))
  (def d (+:int (*:int (+:int var(x) 2:int) 3:int) (*:int (+:int var(x) 2:int) 3:int)))
  (+:int (+:int (+:int var(w) 8:int) var(d)) (call-fn inc))
```

```hir
;; hir -O2 fn=capAndName
fn capAndName (x:int) -> int {nothrow unique}
  (def cv (+:int var(x) 1:int))
  (def inc (fn-ref inc))
  (def w var(cv))
  (block
    (def $cse0 (*:int (+:int var(x) 2:int) 3:int))
    (def d (+:int var($cse0) var($cse0))))
  (+:int (+:int (+:int var(w) 8:int) var(d)) (call-fn inc))
```

## AeGraphBuilder Leftover Obligations and AeGraphExtractor ConstRightFlip Unary

```babble
def mayThrow = fn (x: int): int -> (
    def a = x + 1; def b = a + 1; def c = b + 1
    if c < 0 then (throw exception("neg")) else (x + 1)
)
def obligAndUnary = fn (a: int, b: int): int -> (
    def x = mayThrow(a); def y = mayThrow(b)
    def l = (y + 1) + (x + 1)
    def u = (0 - (a + 1))
    l + u
)
assert(obligAndUnary(2, 3) == 6)
```

```hir
;; hir -O0 fn=obligAndUnary
fn obligAndUnary (a:int, b:int) -> int {pure unique}
  (def x (call-fn mayThrow var(a)))
  (def y (call-fn mayThrow var(b)))
  (def l (+:int (+:int var(y) 1:int) (+:int var(x) 1:int)))
  (def u (-:int 0:int (+:int var(a) 1:int)))
  (+:int var(l) var(u))
```

```hir
;; hir -O1 fn=obligAndUnary
fn obligAndUnary (a:int, b:int) -> int {pure unique}
  (def x
    (block
      (def a#2 (+:int var(a#1) 1:int))
      (def b#2 (+:int var(a#2) 1:int))
      (def c#1 (+:int var(b#2) 1:int))
      (if (<:bool var(c#1) 0:int) (throw (jnew BabbleException "neg")) (+:int var(a#1) 1:int))))
  (def y
    (block
      (def a#3 (+:int var(b#1) 1:int))
      (def b#3 (+:int var(a#3) 1:int))
      (def c#2 (+:int var(b#3) 1:int))
      (if (<:bool var(c#2) 0:int) (throw (jnew BabbleException "neg")) (+:int var(b#1) 1:int))))
  (def l (+:int (+:int var(y) var(x)) 2:int))
  (def u (neg (+:int var(a#1) 1:int)))
  (+:int var(l) var(u))
```

```hir
;; hir -O2 fn=obligAndUnary
fn obligAndUnary (a:int, b:int) -> int {pure unique}
  (def x
    (block
      (def a#2 (+:int var(a#1) 1:int))
      (def c#1 (+:int var(a#1) 3:int))
      (if (<:bool var(c#1) 0:int) (throw (jnew BabbleException "neg")) var(a#2))))
  (def y
    (block
      (def a#3 (+:int var(b) 1:int))
      (def c#2 (+:int var(b) 3:int))
      (if (<:bool var(c#2) 0:int) (throw (jnew BabbleException "neg")) var(a#3))))
  (def l (+:int (+:int var(x) var(y)) 2:int))
  (def u (neg (+:int var(a#1) 1:int)))
  (+:int var(l) var(u))
```

## AeGraphBuilder NonNull, Narrow, and MergeObligations

```babble
# skip interpreter-lean: unsupported: 'enum', 'try', 'for'
def nnNarrow = fn (s: string?, x: int | string, c: bool): int -> (
    def a = s!.length() + s!.length()
    def b = if c then (s!.length()) else (1)
    var y: any = x; if not c then (y = 1)
    def n = (x as int) + (x as int) + (y as int)
    a + b + n
)
assert(nnNarrow("hi", 3, true) == 15 and nnNarrow("hi", 1, false) == 8)
```

```hir
;; hir -O0 fn=nnNarrow
fn nnNarrow (s:obj, x:obj, c:bool) -> int {pure unique}
  (def a (+:int (jcall String.length (nonnull var(s))) (jcall String.length (nonnull var(s)))))
  (def b (if var(c) (block (jcall String.length (nonnull var(s)))) (block 1:int)))
  (def y var(x))
  (if (not var(c)) (box (block (set y (box 1:int)))))
  (def n (+:int (+:int (as var(x) int|int|) (as var(x) int|int|)) (as var(y) int|int|)))
  (+:int (+:int var(a) var(b)) var(n))
```

```hir
;; hir -O1 fn=nnNarrow
fn nnNarrow (s:obj, x:obj, c:bool) -> int {pure unique}
  (def a (+:int (jcall String.length (nonnull var(s))) (jcall String.length (nonnull var(s)))))
  (def b (if var(c) (jcall String.length (nonnull var(s))) 1:int))
  (def y var(x))
  (if (not var(c)) (box (set y (box 1:int))))
  (def n (+:int (+:int (as var(x) int|int|) (as var(x) int|int|)) (as var(y) int|int|)))
  (+:int (+:int var(a) var(b)) var(n))
```

```hir
;; hir -O2 fn=nnNarrow
fn nnNarrow (s:obj, x:obj, c:bool) -> int {pure unique}
  (def a (+:int (jcall String.length (nonnull var(s))) (jcall String.length var(s))))
  (def b (if var(c) (jcall String.length var(s)) 1:int))
  (def y var(x))
  (if (not var(c)) (box (set y (box 1:int))))
  (def n (+:int (+:int (as var(x) int|int|) (as var(x) int|int|)) (as var(y) int|int|)))
  (+:int (+:int var(a) var(b)) var(n))
```

## AeGraphExtractor Plans: TopName, EnumConst, This, VarCse, Helper Call

```babble
def topC = 7
def E = enum (def A; def B)
def helper = fn (x: int): int -> (if x == 999 then (recurse(x)) else (x * 3))
def Box = class (v0: int) (
    def v = v0
    def run = fn (x: int): int -> (
        def d = topC + x; def h = (helper(x) + 1) - (helper(x) + 1)
        def s = this; d + (topC + x) + h + (s.v - this.v) + (if E.A == E.A then (1) else (0))
    )
)
assert(Box(5).run(2) == 19)
```

```hir
;; hir -O0 fn=Box.run
fn Box.run (x:int) -> int {nothrow unique}
  (def d (+:int name(topC) var(x)))
  (def h (-:int (+:int (call-fn helper var(x)) 1:int) (+:int (call-fn helper var(x)) 1:int)))
  (def s this)
  (+:int (+:int (+:int (+:int var(d) (+:int name(topC) var(x))) var(h)) (-:int (get-field var(s).v) (get-this-field v))) (if (==:bool (enum-const E.A#0) (enum-const E.A#0)) (block 1:int) (block 0:int)))
```

```hir
;; hir -O1 fn=Box.run
fn Box.run (x:int) -> int {nothrow unique}
  (def d (+:int var(x) 7:int))
  (def h (-:int (call-fn helper var(x)) (call-fn helper var(x))))
  (def s this)
  (+:int (+:int (+:int var(d) var(x)) (+:int var(h) (-:int (get-field var(s).v) (get-this-field v)))) 8:int)
```

```hir
;; hir -O2 fn=Box.run
fn Box.run (x:int) -> int {nothrow unique}
  (block
    (call-fn helper var(x))
    0:int)
  (+:int (+:int var(x) var(x)) 15:int)
```

## SccpFlowState Slice of Slice and AeGraph Cast If

```babble
# skip interpreter-lean: unsupported: 'enum', 'try', 'for'
def slIf = fn (n: int, c: bool, x: int): int -> (
    def a = array of int (n)
    def s = if n >= 3 then (a.slice(1..<n).slice(0..<1)) else (a.slice(0..<0))
    def r = (if c then (x + 1) else (1 + x)) - 1
    def l = (long(x) + 1L) - 1L
    if n < 0 then (recurse(0, c, x)) else (s.size() + r + int(l))
)
assert(slIf(4, true, 2) == 5)
```

```hir
;; hir -O0 fn=slIf
fn slIf (n:int, c:bool, x:int) -> int {pure unique}
  (def a (array-new SIZE var(n)))
  (def s (if (>=:bool var(n) 3:int) (block (slice-op SUB_RANGE (slice-op OF_RANGE var(a) 1:int var(n)) 0:int 1:int)) (block (slice-op OF_RANGE var(a) 0:int 0:int))))
  (def r (-:int (if var(c) (block (+:int var(x) 1:int)) (block (+:int 1:int var(x)))) 1:int))
  (def l (-:long (+:long (proven-convert[long] var(x)) 1:long) 1:long))
  (if (<:bool var(n) 0:int) (block (tail-call slIf 0:int var(c) var(x))) (block (+:int (+:int (slice-op SIZE var(s)) var(r)) (convert.checked[int] var(l)))))
```

```hir
;; hir -O1 fn=slIf
fn slIf (n:int, c:bool, x:int) -> int {pure unique}
  (def a (array-new SIZE var(n)))
  (def s (if (>=:bool var(n) 3:int) (slice-op SUB_RANGE (slice-op OF_RANGE var(a) 1:int var(n)) 0:int 1:int) (slice-op OF_RANGE var(a) 0:int 0:int)))
  (def r (-:int (if var(c) (+:int var(x) 1:int) (+:int var(x) 1:int)) 1:int))
  (def l (proven-convert[long] var(x)))
  (if (<:bool var(n) 0:int) (tail-call slIf 0:int var(c) var(x)) (+:int (+:int (slice-op SIZE var(s)) var(r)) (convert.checked[int] var(l))))
```

```hir
;; hir -O2 fn=slIf
fn slIf (n:int, c:bool, x:int) -> int {pure unique}
  (def a (array-new SIZE var(n)))
  (def s (if (>=:bool var(n) 3:int) (slice-op SUB_RANGE (slice-op OF_RANGE var(a) 1:int var(n)) 0:int 1:int) (slice-op OF_RANGE var(a) 0:int 0:int)))
  (def l (proven-convert[long] var(x)))
  (+:int (+:int (slice-op SIZE var(s)) var(x)) (proven-convert[int] var(l)))
```

## AeGraphBuilder Var NonNull, Two-Arm MergeObligations, and Widened While

```babble
# skip interpreter-lean: unsupported: 'enum', 'try', 'for'
def bothOblig = fn (s1: string?, s2: string?, c: bool, n: int): int -> (
    var x: string? = s1; if not c then (x = s2)
    def a = x!.length() + x!.length()
    def b = if c then (s1!.length() + 1) else (s2!.length() + 1)
    var k = 0; var t = 0
    while k < n do (t += (k + 1) - 1; k += 1)
    a + b + t
)
assert(bothOblig("hi", "abc", true, 3) == 10)
```

```hir
;; hir -O0 fn=bothOblig
fn bothOblig (s1:obj, s2:obj, c:bool, n:int) -> int {pure unique}
  (def x var(s1))
  (if (not var(c)) (block (set x var(s2))))
  (def a (+:int (jcall String.length (nonnull var(x))) (jcall String.length (nonnull var(x)))))
  (def b (if var(c) (block (+:int (jcall String.length (nonnull var(s1))) 1:int)) (block (+:int (jcall String.length (nonnull var(s2))) 1:int))))
  (def k 0:int)
  (def t 0:int)
  (while (<:bool var(k) var(n))
    (block
      (set t += (-:int (+:int var(k) 1:int) 1:int))
      (set k += 1:int)))
  (+:int (+:int var(a) var(b)) var(t))
```

```hir
;; hir -O1 fn=bothOblig
fn bothOblig (s1:obj, s2:obj, c:bool, n:int) -> int {pure unique}
  (def x var(s1))
  (if (not var(c)) (set x var(s2)))
  (def a (+:int (jcall String.length (nonnull var(x))) (jcall String.length (nonnull var(x)))))
  (def b (if var(c) (+:int (jcall String.length (nonnull var(s1))) 1:int) (+:int (jcall String.length (nonnull var(s2))) 1:int)))
  (def k 0:int)
  (def t 0:int)
  (while (<:bool var(k) var(n))
    (block
      (set t += var(k))
      (set k += 1:int)))
  (+:int (+:int var(a) var(b)) var(t))
```

```hir
;; hir -O2 fn=bothOblig
fn bothOblig (s1:obj, s2:obj, c:bool, n:int) -> int {pure unique}
  (def x var(s1))
  (if (not var(c)) (set x var(s2)))
  (def a (+:int (jcall String.length (nonnull var(x))) (jcall String.length var(x))))
  (def b (if var(c) (+:int (jcall String.length (nonnull var(s1))) 1:int) (+:int (jcall String.length (nonnull var(s2))) 1:int)))
  (def k 0:int)
  (def t 0:int)
  (while (<:bool var(k) var(n))
    (block
      (set t += var(k))
      (set k += 1:int)))
  (+:int (+:int var(a) var(b)) var(t))
```

## AeGraphExtractor Math Static Materialize and Cast Narrow

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: unsupported: 'enum', 'try', 'for'
def aeMath = fn (x: int, y: any): int -> (
    def a = java.lang.Math.abs(0 - x) + java.lang.Math.min(x, x)
    def b = (y as int) + (y as int)
    try (a + b) finally ()
)
assert(aeMath(-3, 2) == 4)
```

```hir
;; hir -O0 fn=aeMath
fn aeMath (x:int, y:obj) -> int {pure unique}
  (def a (+:int (jcall Math.abs (-:int 0:int var(x))) (jcall Math.min var(x) var(x))))
  (def b (+:int (as var(y) int|int|) (as var(y) int|int|)))
  (try
    (block
      (+:int var(a) var(b)))
    (finally))
```

```hir
;; hir -O1 fn=aeMath
fn aeMath (x:int, y:obj) -> int {pure unique}
  (def a (+:int (jcall Math.abs (neg var(x))) (jcall Math.min var(x) var(x))))
  (def b (+:int (as var(y) int|int|) (as var(y) int|int|)))
  (+:int var(a) var(b))
```

```hir
;; hir -O2 fn=aeMath
fn aeMath (x:int, y:obj) -> int {pure unique}
  (def a (+:int (jcall Math.abs (neg var(x))) (jcall Math.min var(x) var(x))))
  (def b (+:int (as var(y) int|int|) (as var(y) int|int|)))
  (+:int var(a) var(b))
```
