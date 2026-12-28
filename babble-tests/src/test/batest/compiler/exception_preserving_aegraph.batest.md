# Exception-Preserving AEGraph Simplifications and Tier 2a Canonicalization

References: `BIP096-I1`, `BIP096-D1`, `BIP096-D2`, `BIP096-D3`, `AeGraph`, `AlgebraicRules`, `BitwiseRules`, `AeGraphControlFlow`.

```babble
# babble preamble
def math = import("std/math")
def mkThrow = fn (x: int): int -> (
    var acc = 0
    for i in 0..<4 do (acc += i)
    match x
        case -99 then (throw exception("neg"))
        case -98 then (throw exception("neg2"))
        case -97 then (throw exception("neg3"))
        else (if x < 0 then (throw exception("neg")) else (100 // x + acc - 6))
)
def mkSpin = fn (x: int): int -> (
    var acc = 0
    for i in 0..<4 do (acc += i)
    if x == 0 then (forever (recurse(x))) else (x + acc)
)
def mkDbl = fn (x: int): double -> (
    var acc = 0.0
    for i in 0..<4 do (acc += double(i))
    if x == 0 then ((acc - acc) / 0.0) else ((acc + 1.0) / 0.0)
)
```

## Self-cancellation, addition/subtraction cancel, and duplicate reuse

```babble
# skip interpreter-lean: unsupported: 'match'
def f = fn (x: int, y: int): int -> (
    def s1 = mkThrow(x) - mkThrow(x)
    def s2 = (mkThrow(x + 1) + mkThrow(y)) - mkThrow(y)
    def s3 = (mkThrow(x + 2) - mkThrow(y + 1)) - mkThrow(x + 2)
    def d = mkThrow(x)
    s1 + s2 + s3 + d
)
assert(f(2, 5) == 67)
assert(try (f(0, 5); false) catch _ (true))
```

```hir
;; hir -O0 fn=f
fn f (x:int, y:int) -> int {pure unique}
  (def s1 (-:int (call-fn mkThrow var(x)) (call-fn mkThrow var(x))))
  (def s2 (-:int (+:int (call-fn mkThrow (+:int var(x) 1:int)) (call-fn mkThrow var(y))) (call-fn mkThrow var(y))))
  (def s3 (-:int (-:int (call-fn mkThrow (+:int var(x) 2:int)) (call-fn mkThrow (+:int var(y) 1:int))) (call-fn mkThrow (+:int var(x) 2:int))))
  (def d (call-fn mkThrow var(x)))
  (+:int (+:int (+:int var(s1) var(s2)) var(s3)) var(d))
```

```hir
;; hir -O1 fn=f
fn f (x:int, y:int) -> int {pure unique}
  (def s1 (-:int (call-fn mkThrow var(x)) (call-fn mkThrow var(x))))
  (def s2 (-:int (+:int (call-fn mkThrow (+:int var(x) 1:int)) (call-fn mkThrow var(y))) (call-fn mkThrow var(y))))
  (def s3 (-:int (-:int (call-fn mkThrow (+:int var(x) 2:int)) (call-fn mkThrow (+:int var(y) 1:int))) (call-fn mkThrow (+:int var(x) 2:int))))
  (def d (call-fn mkThrow var(x)))
  (+:int (+:int (+:int var(s1) var(s2)) var(s3)) var(d))
```

```hir
;; hir -O2 fn=f
fn f (x:int, y:int) -> int {pure unique}
  (block
    (def $cse0 (call-fn mkThrow var(x)))
    (def s2
      (block
        (def $cse1 (call-fn mkThrow (+:int var(x) 1:int)))
        (call-fn mkThrow var(y))
        var($cse1)))
    (def s3
      (block
        (call-fn mkThrow (+:int var(x) 2:int))
        (neg (call-fn mkThrow (+:int var(y) 1:int)))))
    (def d var($cse0)))
  (+:int (+:int var(s2) var(s3)) var(d))
```

## Absorbing mul/bitwise, self-xor, and reflexive equality

```babble
# skip interpreter-lean: unsupported: 'match'
def g = fn (x: int): int -> (
    def z1 = 0 * mkThrow(x)
    def z2 = mkThrow(x) & 0
    def z3 = mkThrow(x) | -1
    def z4 = mkThrow(x) ^ mkThrow(x)
    def b = mkThrow(x) == mkThrow(x)
    z1 + z2 + z3 + z4 + (if b then (10) else (0))
)
assert(g(2) == 9)
assert(try (g(0); false) catch _ (true))
```

```diagnostic
warning[W0011]: Bitwise AND with 0 ('mkThrow(x)&0') always evaluates to 0
  --> <input>:23:14
   |
23 |     def z2 = mkThrow(x) & 0
   |              ^^^^^^^^^^^^^^ always evaluates to 0
```

```hir
;; hir -O0 fn=g
fn g (x:int) -> int {pure unique}
  (def z1 (*:int 0:int (call-fn mkThrow var(x))))
  (def z2 (&:int (call-fn mkThrow var(x)) 0:int))
  (def z3 (|:int (call-fn mkThrow var(x)) -1:int))
  (def z4 (^:int (call-fn mkThrow var(x)) (call-fn mkThrow var(x))))
  (def b (==:bool (call-fn mkThrow var(x)) (call-fn mkThrow var(x))))
  (+:int (+:int (+:int (+:int var(z1) var(z2)) var(z3)) var(z4)) (if var(b) (block 10:int) (block 0:int)))
```

```hir
;; hir -O1 fn=g
fn g (x:int) -> int {pure unique}
  (def z1 (*:int (call-fn mkThrow var(x)) 0:int))
  (def z2 (&:int (call-fn mkThrow var(x)) 0:int))
  (def z3 (|:int (call-fn mkThrow var(x)) -1:int))
  (def z4 (^:int (call-fn mkThrow var(x)) (call-fn mkThrow var(x))))
  (def b (==:bool (call-fn mkThrow var(x)) (call-fn mkThrow var(x))))
  (+:int (+:int (+:int (+:int var(z1) var(z2)) var(z3)) var(z4)) (if var(b) 10:int 0:int))
```

```hir
;; hir -O2 fn=g
fn g (x:int) -> int {pure unique}
  (block
    (call-fn mkThrow var(x))
    0:int)
  9:int
```

## Nested prefix folding: 1 + (a() - a()) and 0 * (a() - a())

```babble
# skip interpreter-lean: unsupported: 'match'
def nest = fn (x: int): int -> (
    def n1 = 1 + (mkThrow(x + 1) - mkThrow(x + 1))
    def n2 = 0 * (mkThrow(x + 2) - mkThrow(x + 2))
    n1 + n2
)
assert(nest(2) == 1)
assert(try (nest(-1); false) catch _ (true))
```

```hir
;; hir -O0 fn=nest
fn nest (x:int) -> int {pure unique}
  (def n1 (+:int 1:int (-:int (call-fn mkThrow (+:int var(x) 1:int)) (call-fn mkThrow (+:int var(x) 1:int)))))
  (def n2 (*:int 0:int (-:int (call-fn mkThrow (+:int var(x) 2:int)) (call-fn mkThrow (+:int var(x) 2:int)))))
  (+:int var(n1) var(n2))
```

```hir
;; hir -O1 fn=nest
fn nest (x:int) -> int {pure unique}
  (def n1 (+:int (-:int (call-fn mkThrow (+:int var(x) 1:int)) (call-fn mkThrow (+:int var(x) 1:int))) 1:int))
  (def n2 (*:int (-:int (call-fn mkThrow (+:int var(x) 2:int)) (call-fn mkThrow (+:int var(x) 2:int))) 0:int))
  (+:int var(n1) var(n2))
```

```hir
;; hir -O2 fn=nest
fn nest (x:int) -> int {pure unique}
  (block
    (call-fn mkThrow (+:int var(x) 1:int))
    1:int)
  (block
    (call-fn mkThrow (+:int var(x) 2:int))
    0:int)
  1:int
```

## Identical if-branches fold while preserving non-droppable condition

```babble
# skip interpreter-lean: unsupported: 'match'
def h = fn (x: int, v: int): int -> (if mkThrow(x) > 0 then (v + 1) else (v + 1))
assert(h(2, 40) == 41)
assert(try (h(0, 40); false) catch _ (true))
```

```diagnostic
warning[W0014]: Duplicate if/else branches: 'then' and 'else' have identical bodies
  --> <input>:21:38
   |
21 | def h = fn (x: int, v: int): int -> (if mkThrow(x) > 0 then (v + 1) else (v + 1))
   |                                      ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^ both branches execute identical code
```

```hir
;; hir -O0 fn=h
fn h (x:int, v:int) -> int {pure unique}
  (if (>:bool (call-fn mkThrow var(x)) 0:int) (block (+:int var(v) 1:int)) (block (+:int var(v) 1:int)))
```

```hir
;; hir -O1 fn=h
fn h (x:int, v:int) -> int {pure unique}
  (if (>:bool (call-fn mkThrow var(x)) 0:int) (+:int var(v) 1:int) (+:int var(v) 1:int))
```

```hir
;; hir -O2 fn=h
fn h (x:int, v:int) -> int {pure unique}
  (block
    (>:bool (call-fn mkThrow var(x)) 0:int)
    (+:int var(v) 1:int))
```

## Tier 2a constant reassociation and single-throw commutative canonicalization

```babble
# skip interpreter-lean: unsupported: 'match'
def t2a = fn (x: int): int -> ((mkThrow(x) + 1) + 2 + (3 + mkThrow(x)))
assert(t2a(2) == 106)
assert(try (t2a(0); false) catch _ (true))
```

```hir
;; hir -O0 fn=t2a
fn t2a (x:int) -> int {pure unique}
  (+:int (+:int (+:int (call-fn mkThrow var(x)) 1:int) 2:int) (+:int 3:int (call-fn mkThrow var(x))))
```

```hir
;; hir -O1 fn=t2a
fn t2a (x:int) -> int {pure unique}
  (+:int (+:int (call-fn mkThrow var(x)) (call-fn mkThrow var(x))) 6:int)
```

```hir
;; hir -O2 fn=t2a
fn t2a (x:int) -> int {pure unique}
  (block
    (def $cse0 (call-fn mkThrow var(x)))
    (+:int (+:int var($cse0) var($cse0)) 6:int))
```

## Non-terminating hermetic deterministic call is preserved across cancellation

```babble
# skip interpreter-lean: unsupported: 'match'
def keepSpin = fn (n: int): int -> (mkSpin(n) - mkSpin(n))
assert(keepSpin(1) == 0)
```

```hir
;; hir -O0 fn=keepSpin
fn keepSpin (n:int) -> int {nothrow idempotent unique}
  (-:int (call-fn mkSpin var(n)) (call-fn mkSpin var(n)))
```

```hir
;; hir -O1 fn=keepSpin
fn keepSpin (n:int) -> int {nothrow idempotent unique}
  (-:int (call-fn mkSpin var(n)) (call-fn mkSpin var(n)))
```

```hir
;; hir -O2 fn=keepSpin
fn keepSpin (n:int) -> int {nothrow idempotent unique}
  (block
    (call-fn mkSpin var(n))
    0:int)
```

## Leftmost BIP062 stacktrace line parity across -O0, -O1, and -O2

```babble
# skip interpreter-lean: unsupported: 'match'
def wrapThrow = fn (d: int, x: int): int -> (
    if d <= 0 then (mkThrow(x) - mkThrow(x)) else (recurse(d - 1, x) + 1)
)
assert(wrapThrow(1, 2) == 1)
println(wrapThrow(1, 0))
```

```error
java.lang.ArithmeticException: / by zero
```

```stacktrace
# stacktrace -O0,-O1,-O2
at mkThrow (<input>:9)
at wrapThrow (<input>:22)
at wrapThrow (<input>:22)
at <module> (<input>:25)
```

## IEEE-754 double exclusions: 0.0 * d(), d() - d(), and d() == d() do not fold

```babble
# skip interpreter-lean: unsupported: double division
def fpCheck = fn (x: int): bool -> (
    def z = 0.0 * mkDbl(x)
    def diff = mkDbl(x) - mkDbl(x)
    def eq = mkDbl(x) == mkDbl(x)
    math.isNaN(z) and math.isNaN(diff) and (eq == (x != 0))
)
assert(fpCheck(0) and fpCheck(1))
```

```hir
;; hir -O0 fn=fpCheck
fn fpCheck (x:int) -> bool {nothrow unique}
  (def z (*:double 0.0:double (call-fn mkDbl var(x))))
  (def diff (-:double (call-fn mkDbl var(x)) (call-fn mkDbl var(x))))
  (def eq (==:bool (call-fn mkDbl var(x)) (call-fn mkDbl var(x))))
  (and (and (call-fn std/math#isNaN$1 var(z)) (call-fn std/math#isNaN$1 var(diff))) (==:bool var(eq) (!=:bool var(x) 0:int)))
```

```hir
;; hir -O1 fn=fpCheck
fn fpCheck (x:int) -> bool {nothrow unique}
  (def z
    (block
      (def $try0 0.0:double)
      (def $try1
        (block
          (def acc#1 0.0:double)
          (for-range i#1 ..< 0:int 4:int
            (block
              (set acc#1 += (proven-convert[double] var(i#1)))))
          (if (==:bool var(x) 0:int) (/:double (-:double var(acc#1) var(acc#1)) 0.0:double) (/:double (+:double var(acc#1) 1.0:double) 0.0:double))))
      (*:double var($try0) var($try1))))
  (def diff
    (block
      (def $try2
        (block
          (def acc#2 0.0:double)
          (for-range i#2 ..< 0:int 4:int
            (block
              (set acc#2 += (proven-convert[double] var(i#2)))))
          (if (==:bool var(x) 0:int) (/:double (-:double var(acc#2) var(acc#2)) 0.0:double) (/:double (+:double var(acc#2) 1.0:double) 0.0:double))))
      (def $try3
        (block
          (def acc#3 0.0:double)
          (for-range i#3 ..< 0:int 4:int
            (block
              (set acc#3 += (proven-convert[double] var(i#3)))))
          (if (==:bool var(x) 0:int) (/:double (-:double var(acc#3) var(acc#3)) 0.0:double) (/:double (+:double var(acc#3) 1.0:double) 0.0:double))))
      (-:double var($try2) var($try3))))
  (def eq (==:bool (block
        (def acc#4 0.0:double)
        (for-range i#4 ..< 0:int 4:int
          (block
            (set acc#4 += (proven-convert[double] var(i#4)))))
        (if (==:bool var(x) 0:int) (/:double (-:double var(acc#4) var(acc#4)) 0.0:double) (/:double (+:double var(acc#4) 1.0:double) 0.0:double))) (call-fn mkDbl var(x))))
  (and (and (==:bool var(eq) (!=:bool var(x) 0:int)) (jcall Double.isNaN var(z))) (jcall Double.isNaN var(diff)))
```

```hir
;; hir -O2 fn=fpCheck
fn fpCheck (x:int) -> bool {nothrow unique}
  (block
    (def $cse0
      (block
        (def acc 0.0:double)
        (for-range i ..< 0:int 4:int
          (block
            (set acc += (proven-convert[double] var(i)))))
        (if (==:bool var(x) 0:int) (/:double (-:double var(acc) var(acc)) 0.0:double) (/:double (+:double var(acc) 1.0:double) 0.0:double))))
    (def z (*:double 0.0:double var($cse0)))
    (def diff (-:double var($cse0) var($cse0)))
    (def eq (==:bool var($cse0) var($cse0))))
  (and (and (==:bool var(eq) (!=:bool var(x) 0:int)) (jcall Double.isNaN var(z))) (jcall Double.isNaN var(diff)))
```

## Non-null and boxed var narrowing

```babble
# skip interpreter-lean: unsupported: '!'
def narrowBox = fn (m: int?, boxArg: any, flag: bool): int -> (
    def v = m! + m!
    var b = boxArg
    if not flag then (b = 0)
    def n1 = if b is int then (b + b) else (0)
    v + n1
)
assert(narrowBox(3, 4, true) == 14 and narrowBox(3, "no", false) == 6)
```

```hir
;; hir -O0 fn=narrowBox
fn narrowBox (m:obj, boxArg:obj, flag:bool) -> int {pure unique}
  (def v (+:int (nonnull var(m)) (nonnull var(m))))
  (def b var(boxArg))
  (if (not var(flag)) (box (block (set b (box 0:int)))))
  (def n1 (if (is var(b) int) (block (+:int (narrow.is[int] var(b)) (narrow.is[int] var(b)))) (block 0:int)))
  (+:int var(v) var(n1))
```

```hir
;; hir -O1 fn=narrowBox
fn narrowBox (m:obj, boxArg:obj, flag:bool) -> int {pure unique}
  (def v (+:int (nonnull var(m)) (nonnull var(m))))
  (def b var(boxArg))
  (if (not var(flag)) (box (set b (box 0:int))))
  (def n1 (if (is var(b) int) (+:int (narrow.is[int] var(b)) (narrow.is[int] var(b))) 0:int))
  (+:int var(v) var(n1))
```

```hir
;; hir -O2 fn=narrowBox
fn narrowBox (m:obj, boxArg:obj, flag:bool) -> int {pure unique}
  (def v (+:int (nonnull var(m)) (nonnull var(m))))
  (def b var(boxArg))
  (if (not var(flag)) (box (set b (box 0:int))))
  (def n1 (if (is var(b) int) (+:int (narrow.is[int] var(b)) (narrow.is[int] var(b))) 0:int))
  (+:int var(v) var(n1))
```

## Exception-preserving AEGraph with record and mutable counter

```babble
# skip interpreter-lean: unsupported: 'class' and 'record'
def CntAe = class (var v: int) (def bump = fn mut (): int -> (this.v += 1; this.v))
def BoxRecAe = record (x: int)
def exAe = fn (c: mut CntAe, flag: bool): int -> (
    if flag then ((c.bump() - c.bump()) + 1) else ((BoxRecAe(5).x + 0) * 1)
)
def cAe = CntAe(0)
assert(exAe(cAe, true) == 0 and cAe.v == 2 and exAe(cAe, false) == 5)
```

```hir
;; hir -O0 fn=exAe
fn exAe (c:obj, flag:bool) -> int {nothrow unique}
  (if var(flag) (block (+:int (-:int (call-method var(c).bump) (call-method var(c).bump)) 1:int)) (block (*:int (+:int (get-field (record-new BoxRecAe 5:int).x) 0:int) 1:int)))
```

```hir
;; hir -O1 fn=exAe
fn exAe (c:obj, flag:bool) -> int {nothrow unique}
  (if var(flag) (+:int (-:int (block
          (set-this-field var(c).v += 1:int)
          (get-field var(c).v)) (block
          (set-this-field var(c).v += 1:int)
          (get-field var(c).v))) 1:int) 5:int)
```

```hir
;; hir -O2 fn=exAe
fn exAe (c:obj, flag:bool) -> int {nothrow unique}
  (if var(flag) (+:int (-:int (block
          (set-this-field var(c).v += 1:int)
          (get-field var(c).v)) (block
          (set-this-field var(c).v += 1:int)
          (get-field var(c).v))) 1:int) 5:int)
```

## AEGraph obligations merge, enum/this/global plans, and helper absorption

```babble
# skip interpreter-lean: unsupported: 'enum' and 'class'
def K = enum ( def A; def B )
def G = 7
def W = class (x: int) (
    var acc = 0
    def tick = fn mut (): int -> (this.acc += 1; this.acc)
    def work = fn mut (k: K, p: int): int -> (
        def r = (this.tick() + 1) + (this.tick() * 0) + (x + x) + G + G
        if k == K.A then (r + p) else (r - p)
    )
)
def w = W(5)
assert(w.work(K.A, 2) == 28 and w.acc == 2)
```

```hir
;; hir -O0 fn=W.work
fn W.work (k:obj, p:int) -> int {mut nothrow unique}
  (def r (+:int (+:int (+:int (+:int (+:int (call-method this.tick) 1:int) (*:int (call-method this.tick) 0:int)) (+:int var(x) var(x))) name(G)) name(G)))
  (if (==:bool var(k) (enum-const K.A#0)) (block (+:int var(r) var(p))) (block (-:int var(r) var(p))))
```

```hir
;; hir -O1 fn=W.work
fn W.work (k:obj, p:int) -> int {mut nothrow unique}
  (def r (+:int (+:int (block
          (set-this-field acc += 1:int)
          (get-this-field acc)) (+:int (*:int (block
              (set-this-field acc += 1:int)
              (get-this-field acc)) 0:int) (+:int var(x) var(x)))) 15:int))
  (if (==:bool var(k) (enum-const K.A#0)) (+:int var(r) var(p)) (-:int var(r) var(p)))
```

```hir
;; hir -O2 fn=W.work
fn W.work (k:obj, p:int) -> int {mut nothrow unique}
  (def r
    (block
      (def $cse0
        (block
          (set-this-field acc += 1:int)
          (get-this-field acc)))
      (block
        (set-this-field acc += 1:int)
        (get-this-field acc))
      (+:int (+:int var($cse0) (+:int var(x) var(x))) 15:int)))
  (if (==:bool var(k) (enum-const K.A#0)) (+:int var(r) var(p)) (-:int var(r) var(p)))
```

## Non-null repeated coercion, widening rank, and checked type fallback

```babble
# skip interpreter-lean: unsupported: 'class' and '!'
def OB = class (var cnt: int) (
    def next = fn mut (): int? -> (this.cnt += 1; if this.cnt > 0 then (this.cnt) else (null))
)
def nonNullCases = fn (m: int?, a: any, ob: mut OB): int -> (
    def p = m!
    def q = m!
    def w = long(m!) + 1L
    def c = (a as int?)!
    p + q + int(w) + c + ob.next()!
)
def ob = OB(0)
assert(nonNullCases(3, 5, ob) == 16 and ob.cnt == 1)
```

```hir
;; hir -O0 fn=nonNullCases
fn nonNullCases (m:obj, a:obj, ob:obj) -> int {unique}
  (def p (nonnull var(m)))
  (def q (nonnull var(m)))
  (def w (+:long (proven-convert[long] (nonnull var(m))) 1:long))
  (def c (nonnull (as var(a) union|int?|int%7Cint%7C,null%7Cnull%7C)))
  (+:int (+:int (+:int (+:int var(p) var(q)) (convert.checked[int] var(w))) var(c)) (nonnull (call-method var(ob).next)))
```

```hir
;; hir -O1 fn=nonNullCases
fn nonNullCases (m:obj, a:obj, ob:obj) -> int {unique}
  (def p (nonnull var(m)))
  (def q (nonnull var(m)))
  (def w (+:long (proven-convert[long] (nonnull var(m))) 1:long))
  (def c (nonnull (as var(a) union|int?|int%7Cint%7C,null%7Cnull%7C)))
  (+:int (+:int (+:int (+:int var(p) var(q)) (convert.checked[int] var(w))) var(c)) (nonnull (block
        (set-this-field var(ob).cnt += 1:int)
        (if (>:bool (get-field var(ob).cnt) 0:int) (box (get-field var(ob).cnt)) null))))
```

```hir
;; hir -O2 fn=nonNullCases
fn nonNullCases (m:obj, a:obj, ob:obj) -> int {unique}
  (def p (nonnull var(m)))
  (def q (nonnull var(m)))
  (def w (+:long (proven-convert[long] (nonnull var(m))) 1:long))
  (def c (nonnull (as var(a) union|int?|int%7Cint%7C,null%7Cnull%7C)))
  (+:int (+:int (+:int (+:int var(p) var(q)) (convert.checked[int] var(w))) var(c)) (nonnull (block
        (set-this-field var(ob).cnt += 1:int)
        (block
          (def $cse0 (get-field var(ob).cnt))
          (if (>:bool var($cse0) 0:int) (box var($cse0)) null)))))
```

## Materialize unary negation, bitwise not, boolean not, and constant-right flip

```babble
# skip interpreter-lean: unsupported: 'match'
def matNodes = fn (x: int, b: bool, s: string, t: string): int -> (
    def u1 = -(-x) + (-(x + 0))
    def u2 = ~(~x) + (~(x ^ 0))
    def u3 = if (not (not b)) and (1 + x == x + 1) then (2) else (0)
    def u4 = if (s + "") == (t + "") then (1) else (0)
    u1 + u2 + u3 + u4
)
assert(matNodes(7, true, "a", "a") == 2 and matNodes(7, false, "a", "b") == -1)
```

```hir
;; hir -O0 fn=matNodes
fn matNodes (x:int, b:bool, s:obj, t:obj) -> int {nothrow unique}
  (def u1 (+:int (neg (neg var(x))) (neg (+:int var(x) 0:int))))
  (def u2 (+:int (bitnot (bitnot var(x))) (bitnot (^:int var(x) 0:int))))
  (def u3 (if (and (not (not var(b))) (==:bool (+:int 1:int var(x)) (+:int var(x) 1:int))) (block 2:int) (block 0:int)))
  (def u4 (if (==:bool (+:obj var(s) "") (+:obj var(t) "")) (block 1:int) (block 0:int)))
  (+:int (+:int (+:int var(u1) var(u2)) var(u3)) var(u4))
```

```hir
;; hir -O1 fn=matNodes
fn matNodes (x:int, b:bool, s:obj, t:obj) -> int {nothrow unique}
  (def u2 (+:int var(x) (bitnot var(x))))
  (def u3 (if (and var(b) true:bool) 2:int 0:int))
  (def u4 (if (==:bool (+:obj var(s) "") (+:obj var(t) "")) 1:int 0:int))
  (+:int (+:int var(u2) var(u3)) var(u4))
```

```hir
;; hir -O2 fn=matNodes
fn matNodes (x:int, b:bool, s:obj, t:obj) -> int {nothrow unique}
  (block
    (def $cse0 (bitnot var(x)))
    (def u2 (+:int var(x) var($cse0))))
  (def u3 (if var(b) 2:int 0:int))
  (def u4 (if (==:bool (+:obj var(s) "") (+:obj var(t) "")) 1:int 0:int))
  (+:int (+:int var(u2) var(u3)) var(u4))
```

## AEGraph helper absorption and shift-bitwise safe helper rewrites

```babble
# skip interpreter-lean: unsupported: 'match'
def aeHelpers = fn (x: int, y: int, z: long): long -> (
    def a = ((x + y) - y) + ((x - y) + y)
    def b = ((x << 2) & -1) | 0
    def c = (z + 0L) + (z | -1L)
    long(a + b) + c
)
assert(aeHelpers(3, 5, 10L) == 27L)
```

```hir
;; hir -O0 fn=aeHelpers
fn aeHelpers (x:int, y:int, z:long) -> long {nothrow unique}
  (def a (+:int (-:int (+:int var(x) var(y)) var(y)) (+:int (-:int var(x) var(y)) var(y))))
  (def b (|:int (&:int (<<:int var(x) 2:int) -1:int) 0:int))
  (def c (+:long (+:long var(z) 0:long) (|:long var(z) -1:long)))
  (+:long (proven-convert[long] (+:int var(a) var(b))) var(c))
```

```hir
;; hir -O1 fn=aeHelpers
fn aeHelpers (x:int, y:int, z:long) -> long {nothrow unique}
  (def a (+:int var(x) var(x)))
  (def b (<<:int var(x) 2:int))
  (def c (+:long var(z) -1:long))
  (+:long (proven-convert[long] (+:int var(a) var(b))) var(c))
```

```hir
;; hir -O2 fn=aeHelpers
fn aeHelpers (x:int, y:int, z:long) -> long {nothrow unique}
  (def a (+:int var(x) var(x)))
  (def b (<<:int var(x) 2:int))
  (def c (+:long var(z) -1:long))
  (+:long (proven-convert[long] (+:int var(a) var(b))) var(c))
```

## AEGraph min max abs helpers and const right flip

```babble
# skip interpreter-lean: unsupported: 'match'
def helperOps = fn (a: int, b: int, c: bool): int -> (
    def m1 = (if a < b then (a) else (b)) + (if a < b then (b) else (a))
    def m2 = (if a < 0 then (-a) else (a)) + (if not c then (a) else (b))
    def m3 = if c then (if c then (a) else (b)) else (if c then (b) else (a))
    (1 + a) + (2 + m1) + m2 + m3
)
assert(helperOps(3, 5, true) == 25 and helperOps(-2, 4, false) == 1)
```

```hir
;; hir -O0 fn=helperOps
fn helperOps (a:int, b:int, c:bool) -> int {nothrow unique}
  (def m1 (+:int (if (<:bool var(a) var(b)) (block var(a)) (block var(b))) (if (<:bool var(a) var(b)) (block var(b)) (block var(a)))))
  (def m2 (+:int (if (<:bool var(a) 0:int) (block (neg var(a))) (block var(a))) (if (not var(c)) (block var(a)) (block var(b)))))
  (def m3 (if var(c) (block (if var(c) (block var(a)) (block var(b)))) (block (if var(c) (block var(b)) (block var(a))))))
  (+:int (+:int (+:int (+:int 1:int var(a)) (+:int 2:int var(m1))) var(m2)) var(m3))
```

```hir
;; hir -O1 fn=helperOps
fn helperOps (a:int, b:int, c:bool) -> int {nothrow unique}
  (def m1 (+:int (if (<:bool var(a) var(b)) var(a) var(b)) (if (<:bool var(a) var(b)) var(b) var(a))))
  (def m2 (+:int (if (<:bool var(a) 0:int) (neg var(a)) var(a)) (if (not var(c)) var(a) var(b))))
  (def m3 (if var(c) (if var(c) var(a) var(b)) (if var(c) var(b) var(a))))
  (+:int (+:int (+:int (+:int var(a) var(m1)) 3:int) var(m2)) var(m3))
```

```hir
;; hir -O2 fn=helperOps
fn helperOps (a:int, b:int, c:bool) -> int {nothrow unique}
  (block
    (def $cse0 (<:bool var(a) var(b)))
    (def m1 (+:int (if var($cse0) var(a) var(b)) (if var($cse0) var(b) var(a)))))
  (def m2 (+:int (if (<:bool var(a) 0:int) (neg var(a)) var(a)) (if (not var(c)) var(a) var(b))))
  (def m3 (if var(c) (if var(c) var(a) var(b)) (if var(c) var(b) var(a))))
  (+:int (+:int (+:int (+:int var(a) var(m1)) 3:int) var(m2)) var(m3))
```

## AEGraph nested add const merge and string concat

```babble
# skip interpreter-lean: unsupported: 'match'
def aeStr = fn (x: int, y: int, s: string): string -> (
    def z = (x + 1) + (y + 2)
    def t = ("a" + "b") + (s + "")
    t + ":" + string(z)
)
assert(aeStr(3, 4, "hi") == "abhi:10")
```

```hir
;; hir -O0 fn=aeStr
fn aeStr (x:int, y:int, s:obj) -> obj {nothrow unique}
  (def z (+:int (+:int var(x) 1:int) (+:int var(y) 2:int)))
  (def t (+:obj (+:obj "a" "b") (+:obj var(s) "")))
  (+:obj (+:obj var(t) ":") (call name(string) var(z)))
```

```hir
;; hir -O1 fn=aeStr
fn aeStr (x:int, y:int, s:obj) -> obj {nothrow unique}
  (def z (+:int (+:int var(x) var(y)) 3:int))
  (def t (+:obj "ab" (+:obj var(s) "")))
  (+:obj (+:obj var(t) ":") (call name(string) var(z)))
```

```hir
;; hir -O2 fn=aeStr
fn aeStr (x:int, y:int, s:obj) -> obj {nothrow unique}
  (def z (+:int (+:int var(x) var(y)) 3:int))
  (def t (+:obj "ab" (+:obj var(s) "")))
  (+:obj (+:obj var(t) ":") (call name(string) var(z)))
```

## AEGraph ThisPlan, NamePlan, and GVN downward redirect

```babble
# skip interpreter-lean: unsupported: 'match'
def gVal = 7
def ThisBox = class (v0: int) (
    def v = v0
    def eqSelf = fn (x: int): int -> (
        def t1 = this; def t2 = this
        def c = (x + gVal) - gVal
        if t1 == t2 then (c + this.v) else (0)
    )
)
assert(ThisBox(5).eqSelf(4) == 9)
```

```hir
;; hir -O0 fn=ThisBox.eqSelf
fn ThisBox.eqSelf (x:int) -> int {nothrow unique}
  (def t1 this)
  (def t2 this)
  (def c (-:int (+:int var(x) name(gVal)) name(gVal)))
  (if (==:bool var(t1) var(t2)) (block (+:int var(c) (get-this-field v))) (block 0:int))
```

```hir
;; hir -O1 fn=ThisBox.eqSelf
fn ThisBox.eqSelf (x:int) -> int {nothrow unique}
  (def t1 this)
  (def t2 this)
  (def c var(x))
  (if (==:bool var(t1) var(t2)) (+:int var(c) (get-this-field v)) 0:int)
```

```hir
;; hir -O2 fn=ThisBox.eqSelf
fn ThisBox.eqSelf (x:int) -> int {nothrow unique}
  (if (==:bool this this) (+:int var(x) (get-this-field v)) 0:int)
```

## AEGraph non-null on impure nullable operand

```babble
# skip interpreter-lean: unsupported: 'match'
def NBox = class (v: int) ( def x = v )
def mayBox = fn (k: int): NBox? -> (if k > 0 then (NBox(3)) else (null))
def useNonNull = fn (k: int): int -> (
    def b = mayBox(k)!
    b.x + 1 - 1
)
assert(useNonNull(1) == 3)
```

```hir
;; hir -O0 fn=useNonNull
fn useNonNull (k:int) -> int {pure unique}
  (def b (nonnull (call-fn mayBox var(k))))
  (-:int (+:int (get-field var(b).x) 1:int) 1:int)
```

```hir
;; hir -O1 fn=useNonNull
fn useNonNull (k:int) -> int {pure unique}
  (def b (nonnull (if (>:bool var(k) 0:int) (direct-new NBox 3:int) null)))
  (get-field var(b).x)
```

```hir
;; hir -O2 fn=useNonNull
fn useNonNull (k:int) -> int {pure unique}
  (def b (nonnull (if (>:bool var(k) 0:int) (direct-new NBox 3:int) null)))
  (get-field var(b).x)
```
