# BIP057: Acyclic E-Graph Cross-Statement, Bitwise, Conversion & Branch-Equality Specs

References: `BIP057-D1`–`BIP057-D6`, `BIP057-I1`–`BIP057-I4`, `AeGraph`, `BitwiseRules`, `ConversionRules`, `HirAeGraphPass`, `HirENodeSupport`.

## Cross-statement additive/subtractive inverse folding and constant gathering

```babble
def crossArith = fn (x: int, k: int): int -> (
    def y = x + k
    def a = y - k
    def z = x - k
    def b = z + k
    def c = x + 3
    def d = c + 4
    a + b + (d - x)
)
assert(crossArith(10, 5) == 27 and crossArith(-2147483648, 7) == 7)
```

```hir
;; hir -O0 fn=crossArith
fn crossArith (x:int, k:int) -> int {nothrow unique}
  (def y (+:int var(x) var(k)))
  (def a (-:int var(y) var(k)))
  (def z (-:int var(x) var(k)))
  (def b (+:int var(z) var(k)))
  (def c (+:int var(x) 3:int))
  (def d (+:int var(c) 4:int))
  (+:int (+:int var(a) var(b)) (-:int var(d) var(x)))
```

```hir
;; hir -O1 fn=crossArith
fn crossArith (x:int, k:int) -> int {nothrow unique}
  (def y (+:int var(x) var(k)))
  (def a (-:int var(y) var(k)))
  (def z (-:int var(x) var(k)))
  (def b (+:int var(z) var(k)))
  (def c (+:int var(x) 3:int))
  (def d (+:int var(c) 4:int))
  (+:int (+:int var(a) var(b)) (-:int var(d) var(x)))
```

```hir
;; hir -O2 fn=crossArith
fn crossArith (x:int, k:int) -> int {nothrow unique}
  (def d (+:int var(x) 7:int))
  (+:int var(x) var(d))
```

## Cross-statement multiplicative constant gathering and two-sided add gathering

```babble
def crossMulAdd = fn (x: int, y: int): int -> (
    def a = x * 2
    def b = a * 3
    def p = x + 10
    def q = y + 20
    b + (p + q)
)
assert(crossMulAdd(4, 5) == 63)
```

```hir
;; hir -O0 fn=crossMulAdd
fn crossMulAdd (x:int, y:int) -> int {nothrow unique}
  (def a (*:int var(x) 2:int))
  (def b (*:int var(a) 3:int))
  (def p (+:int var(x) 10:int))
  (def q (+:int var(y) 20:int))
  (+:int var(b) (+:int var(p) var(q)))
```

```hir
;; hir -O1 fn=crossMulAdd
fn crossMulAdd (x:int, y:int) -> int {nothrow unique}
  (def a (*:int var(x) 2:int))
  (def b (*:int var(a) 3:int))
  (def p (+:int var(x) 10:int))
  (def q (+:int var(y) 20:int))
  (+:int var(b) (+:int var(p) var(q)))
```

```hir
;; hir -O2 fn=crossMulAdd
fn crossMulAdd (x:int, y:int) -> int {nothrow unique}
  (def b (*:int var(x) 6:int))
  (def p (+:int var(x) 10:int))
  (def q (+:int var(y) 20:int))
  (+:int var(b) (+:int var(p) var(q)))
```

## Cross-statement boolean and comparison negation

```babble
def crossBool = fn (a: int, b: int, flag: bool): bool -> (
    def eq = a == b
    def neq = not eq
    def nb = not flag
    neq and (not nb)
)
assert(crossBool(1, 2, true) and not crossBool(2, 2, true) and not crossBool(1, 2, false))
```

```hir
;; hir -O0 fn=crossBool
fn crossBool (a:int, b:int, flag:bool) -> bool {nothrow unique}
  (def eq (==:bool var(a) var(b)))
  (def neq (not var(eq)))
  (def nb (not var(flag)))
  (and var(neq) (not var(nb)))
```

```hir
;; hir -O1 fn=crossBool
fn crossBool (a:int, b:int, flag:bool) -> bool {nothrow unique}
  (def eq (==:bool var(a) var(b)))
  (def neq (not var(eq)))
  (def nb (not var(flag)))
  (and var(neq) (not var(nb)))
```

```hir
;; hir -O2 fn=crossBool
fn crossBool (a:int, b:int, flag:bool) -> bool {nothrow unique}
  (def neq (!=:bool var(a) var(b)))
  (and var(neq) var(flag))
```

## Unified store-to-load forwarding composed with cross-statement algebra

```babble
def Cell = class (v0: int) (
    var v = v0
    def storeAlg = fn mut (x: int): int -> (
        this.v = x + 1
        def r1 = this.v - 1
        this.v = x
        r1 + (this.v - x)
    )
)
def c = Cell(0)
assert(c.storeAlg(42) == 42 and c.v == 42)
```

```hir
;; hir -O0 fn=Cell.storeAlg
fn Cell.storeAlg (x:int) -> int {mut nothrow unique}
  (set-this-field v (+:int var(x) 1:int))
  (def r1 (-:int (get-this-field v) 1:int))
  (set-this-field v var(x))
  (+:int var(r1) (-:int (get-this-field v) var(x)))
```

```hir
;; hir -O1 fn=Cell.storeAlg
fn Cell.storeAlg (x:int) -> int {mut nothrow unique}
  (set-this-field v (+:int var(x) 1:int))
  (def r1 (-:int (get-this-field v) 1:int))
  (set-this-field v var(x))
  (+:int var(r1) (-:int (get-this-field v) var(x)))
```

```hir
;; hir -O2 fn=Cell.storeAlg
fn Cell.storeAlg (x:int) -> int {mut nothrow unique}
  (set-this-field v (+:int var(x) 1:int))
  (set-this-field v var(x))
  var(x)
```

## Cross-statement injective cancellation with negation

```babble
def enc = fn axiom pure nothrow injective (n: int): int -> (n * 3 + 1)
def checkInjNeg = fn (a: int, b: int): bool -> (
    def ea = enc(a)
    def eb = enc(b)
    not (ea == eb)
)
assert(checkInjNeg(1, 2) and not checkInjNeg(5, 5))
```

```hir
;; hir -O0 fn=checkInjNeg
fn checkInjNeg (a:int, b:int) -> bool {nothrow commutative unique}
  (def ea (call-fn enc var(a)))
  (def eb (call-fn enc var(b)))
  (not (==:bool var(ea) var(eb)))
```

```hir
;; hir -O1 fn=checkInjNeg
fn checkInjNeg (a:int, b:int) -> bool {nothrow commutative unique}
  (def ea (+:int (*:int var(a) 3:int) 1:int))
  (def eb (+:int (*:int var(b) 3:int) 1:int))
  (!=:bool var(ea) var(eb))
```

```hir
;; hir -O2 fn=checkInjNeg
fn checkInjNeg (a:int, b:int) -> bool {nothrow commutative unique}
  (!=:bool var(a) var(b))
```

## Bitwise identities, complement laws, and constant gathering

```babble
# skip babblebabble: expects front-end warnings
def bitLaws = fn (x: int, y: int): int -> (
    def a = (x & 0) + (x & -1) + (x & x) + (x & ~x)
    def b = (x | 0) + (x | x) + (x | ~x)
    def c = (x ^ 0) + (x ^ x) + (x ^ ~x) + (~~x)
    def d = ((x ^ y) ^ y) + ((x & 15) & 7) + ((x | 4) | 2) + ((x ^ 3) ^ 5)
    a + b + c + d
)
assert(bitLaws(11, 29) == 22 + 21 + 21 + 42)
```

```diagnostic
warning[W0011]: Bitwise AND with 0 ('x&0') always evaluates to 0
  --> <input>:2:14
   |
 2 |     def a = (x & 0) + (x & -1) + (x & x) + (x & ~x)
   |              ^^^^^ always evaluates to 0

warning[W0013]: Identical operands on '&' ('x')
  --> <input>:2:35
   |
 2 |     def a = (x & 0) + (x & -1) + (x & x) + (x & ~x)
   |                                   ^^^^^ both operands of '&' are identical

warning[W0013]: Identical operands on '|' ('x')
  --> <input>:3:24
   |
 3 |     def b = (x | 0) + (x | x) + (x | ~x)
   |                        ^^^^^ both operands of '|' are identical

warning[W0013]: Identical operands on '^' ('x')
  --> <input>:4:24
   |
 4 |     def c = (x ^ 0) + (x ^ x) + (x ^ ~x) + (~~x)
   |                        ^^^^^ both operands of '^' are identical
```

```hir
;; hir -O0 fn=bitLaws
fn bitLaws (x:int, y:int) -> int {nothrow unique}
  (def a (+:int (+:int (+:int (&:int var(x) 0:int) (&:int var(x) -1:int)) (&:int var(x) var(x))) (&:int var(x) (bitnot var(x)))))
  (def b (+:int (+:int (|:int var(x) 0:int) (|:int var(x) var(x))) (|:int var(x) (bitnot var(x)))))
  (def c (+:int (+:int (+:int (^:int var(x) 0:int) (^:int var(x) var(x))) (^:int var(x) (bitnot var(x)))) (bitnot (bitnot var(x)))))
  (def d (+:int (+:int (+:int (^:int (^:int var(x) var(y)) var(y)) (&:int (&:int var(x) 15:int) 7:int)) (|:int (|:int var(x) 4:int) 2:int)) (^:int (^:int var(x) 3:int) 5:int)))
  (+:int (+:int (+:int var(a) var(b)) var(c)) var(d))
```

```hir
;; hir -O1 fn=bitLaws
fn bitLaws (x:int, y:int) -> int {nothrow unique}
  (def a (+:int var(x) var(x)))
  (def b (+:int (+:int var(x) var(x)) -1:int))
  (def c (+:int (+:int var(x) -1:int) var(x)))
  (def d (+:int (+:int (+:int var(x) (&:int var(x) 7:int)) (|:int var(x) 6:int)) (^:int var(x) 6:int)))
  (+:int (+:int (+:int var(a) var(b)) var(c)) var(d))
```

```hir
;; hir -O2 fn=bitLaws
fn bitLaws (x:int, y:int) -> int {nothrow unique}
  (def a (+:int var(x) var(x)))
  (def b (+:int var(a) -1:int))
  (def d (+:int (+:int (+:int var(x) (&:int var(x) 7:int)) (|:int var(x) 6:int)) (^:int var(x) 6:int)))
  (+:int (+:int (+:int var(a) var(b)) var(b)) var(d))
```

## Long bitwise identities, shift-zero/masking, and boolean bitwise laws

```babble
# skip interpreter-lean: unsupported: 'long'
def shI = fn (v: int, s: int): int -> (v << s)
def shL = fn (v: long, s: int): long -> (v << s)
def shiftLaws = fn (x: int, lx: long): long -> (
    def s1 = (x << 0) + (x >> 0) + (x >>> 0) + shI(x, 32) + (0 << x) + (0 >> x) + (0 >>> x)
    def s2 = (lx << 0) + (lx >> 0) + (lx >>> 0) + shL(lx, 64) + (lx & -1L) + (lx | 0L) + (lx ^ 0L)
    long(s1) + s2
)
assert(shiftLaws(7, 10L) == 98L)
```

```hir
;; hir -O0 fn=shiftLaws
fn shiftLaws (x:int, lx:long) -> long {nothrow unique}
  (def s1 (+:int (+:int (+:int (+:int (+:int (+:int (<<:int var(x) 0:int) (>>:int var(x) 0:int)) (>>>:int var(x) 0:int)) (call-fn shI var(x) 32:int)) (<<:int 0:int var(x))) (>>:int 0:int var(x))) (>>>:int 0:int var(x))))
  (def s2 (+:long (+:long (+:long (+:long (+:long (+:long (<<:long var(lx) 0:int) (>>:long var(lx) 0:int)) (>>>:long var(lx) 0:int)) (call-fn shL var(lx) 64:int)) (&:long var(lx) -1:long)) (|:long var(lx) 0:long)) (^:long var(lx) 0:long)))
  (+:long (proven-convert[long] var(s1)) var(s2))
```

```hir
;; hir -O1 fn=shiftLaws
fn shiftLaws (x:int, lx:long) -> long {nothrow unique}
  (def s1 (+:int (+:int var(x) (+:int var(x) var(x))) var(x)))
  (def s2 (+:long (+:long (+:long (+:long (+:long (+:long var(lx) var(lx)) var(lx)) var(lx)) var(lx)) var(lx)) var(lx)))
  (+:long (proven-convert[long] var(s1)) var(s2))
```

```hir
;; hir -O2 fn=shiftLaws
fn shiftLaws (x:int, lx:long) -> long {nothrow unique}
  (def s1 (+:int (+:int (+:int var(x) var(x)) var(x)) var(x)))
  (def s2 (+:long (+:long (+:long (+:long (+:long (+:long var(lx) var(lx)) var(lx)) var(lx)) var(lx)) var(lx)) var(lx)))
  (+:long (proven-convert[long] var(s1)) var(s2))
```

## Boolean bitwise identities (`&`, `|`, `^`)

```babble
# skip babblebabble: expects front-end warnings
def boolBitLaws = fn (p: bool): bool -> (
    (p & true) and (p | false) and (p ^ false) and (p & p) and (p | p) and not (p ^ p) and not (p & false) and (p | true)
)
assert(boolBitLaws(true) and not boolBitLaws(false))
```

```diagnostic
warning[W0013]: Identical operands on '&' ('p')
  --> <input>:2:53
   |
 2 |     (p & true) and (p | false) and (p ^ false) and (p & p) and (p | p) and not (p ^ p) and not (p & false) and (p | true)
   |                                                     ^^^^^ both operands of '&' are identical

warning[W0013]: Identical operands on '|' ('p')
  --> <input>:2:65
   |
 2 |     (p & true) and (p | false) and (p ^ false) and (p & p) and (p | p) and not (p ^ p) and not (p & false) and (p | true)
   |                                                                 ^^^^^ both operands of '|' are identical

warning[W0013]: Identical operands on '^' ('p')
  --> <input>:2:81
   |
 2 |     (p & true) and (p | false) and (p ^ false) and (p & p) and (p | p) and not (p ^ p) and not (p & false) and (p | true)
   |                                                                                 ^^^^^ both operands of '^' are identical
```

```hir
;; hir -O0 fn=boolBitLaws
fn boolBitLaws (p:bool) -> bool {nothrow unique}
  (and (and (and (and (and (and (and (&:bool var(p) true:bool) (|:bool var(p) false:bool)) (^:bool var(p) false:bool)) (&:bool var(p) var(p))) (|:bool var(p) var(p))) (not (^:bool var(p) var(p)))) (not (&:bool var(p) false:bool))) (|:bool var(p) true:bool))
```

```hir
;; hir -O1 fn=boolBitLaws
fn boolBitLaws (p:bool) -> bool {nothrow unique}
  (and (and (and (and (and (and (and var(p) var(p)) var(p)) var(p)) var(p)) true:bool) true:bool) true:bool)
```

```hir
;; hir -O2 fn=boolBitLaws
fn boolBitLaws (p:bool) -> bool {nothrow unique}
  (and (and (and (and var(p) var(p)) var(p)) var(p)) var(p))
```

## Scoped path-sensitive branch equality (`if a == b`, `if a != b` else, `not`)

```babble
def branchEq = fn (a: int, b: int): int -> (
    def r1 = if a == b then (a - b) else (1)
    def r2 = if a != b then (2) else (a - b)
    def r3 = if not (a != b) then (a - b) else (5)
    r1 + r2 + r3
)
assert(branchEq(5, 5) == 0 and branchEq(1, 2) == 8)
```

```hir
;; hir -O0 fn=branchEq
fn branchEq (a:int, b:int) -> int {nothrow unique}
  (def r1 (if (==:bool var(a) var(b)) (block (-:int var(a) var(b))) (block 1:int)))
  (def r2 (if (!=:bool var(a) var(b)) (block 2:int) (block (-:int var(a) var(b)))))
  (def r3 (if (not (!=:bool var(a) var(b))) (block (-:int var(a) var(b))) (block 5:int)))
  (+:int (+:int var(r1) var(r2)) var(r3))
```

```hir
;; hir -O1 fn=branchEq
fn branchEq (a:int, b:int) -> int {nothrow unique}
  (def r1 (if (==:bool var(a) var(b)) (-:int var(a) var(b)) 1:int))
  (def r2 (if (!=:bool var(a) var(b)) 2:int (-:int var(a) var(b))))
  (def r3 (if (==:bool var(a) var(b)) (-:int var(a) var(b)) 5:int))
  (+:int (+:int var(r1) var(r2)) var(r3))
```

```hir
;; hir -O2 fn=branchEq
fn branchEq (a:int, b:int) -> int {nothrow unique}
  (block
    (def $cse0 (==:bool var(a) var(b)))
    (def r1 (if var($cse0) 0:int 1:int))
    (def r2 (if (!=:bool var(a) var(b)) 2:int 0:int))
    (def r3 (if var($cse0) 0:int 5:int)))
  (+:int (+:int var(r1) var(r2)) var(r3))
```

## Scoped branch equality through conjunctive `and` / De Morgan `or` chains

```babble
def branchEqChain = fn (a: int, b: int, c: int): int -> (
    def r1 = if a == b and b == c then (a - c) else (3)
    def r2 = if a == b and a == 5 then (a + b) else (4)
    def r3 = if a != 1 or b != 2 then (6) else (a + b)
    r1 + r2 + r3
)
assert(branchEqChain(5, 5, 5) == 16 and branchEqChain(1, 2, 3) == 10)
```

```hir
;; hir -O0 fn=branchEqChain
fn branchEqChain (a:int, b:int, c:int) -> int {nothrow unique}
  (def r1 (if (and (==:bool var(a) var(b)) (==:bool var(b) var(c))) (block (-:int var(a) var(c))) (block 3:int)))
  (def r2 (if (and (==:bool var(a) var(b)) (==:bool var(a) 5:int)) (block (+:int var(a) var(b))) (block 4:int)))
  (def r3 (if (or (!=:bool var(a) 1:int) (!=:bool var(b) 2:int)) (block 6:int) (block (+:int var(a) var(b)))))
  (+:int (+:int var(r1) var(r2)) var(r3))
```

```hir
;; hir -O1 fn=branchEqChain
fn branchEqChain (a:int, b:int, c:int) -> int {nothrow unique}
  (def r1 (if (and (==:bool var(a) var(b)) (==:bool var(b) var(c))) (-:int var(a) var(c)) 3:int))
  (def r2 (if (and (==:bool var(a) var(b)) (==:bool var(a) 5:int)) (+:int var(a) var(b)) 4:int))
  (def r3 (if (or (!=:bool var(a) 1:int) (!=:bool var(b) 2:int)) 6:int (+:int var(a) var(b))))
  (+:int (+:int var(r1) var(r2)) var(r3))
```

```hir
;; hir -O2 fn=branchEqChain
fn branchEqChain (a:int, b:int, c:int) -> int {nothrow unique}
  (block
    (def $cse0 (==:bool var(a) var(b)))
    (def r1 (if (and var($cse0) (==:bool var(b) var(c))) 0:int 3:int))
    (def r2 (if (and var($cse0) (==:bool var(a) 5:int)) 10:int 4:int)))
  (def r3 (if (or (!=:bool var(a) 1:int) (!=:bool var(b) 2:int)) 6:int 3:int))
  (+:int (+:int var(r1) var(r2)) var(r3))
```

## Scoped branch equality on `string`

```babble
def branchEqStr = fn (s1: string, s2: string): int -> (
    if s1 == s2 then (if s1 == s2 then (10) else (99)) else (20)
)
assert(branchEqStr("hi", "hi") == 10 and branchEqStr("a", "b") == 20)
```

```hir
;; hir -O0 fn=branchEqStr
fn branchEqStr (s1:obj, s2:obj) -> int {nothrow commutative unique}
  (if (==:bool var(s1) var(s2)) (block (if (==:bool var(s1) var(s2)) (block 10:int) (block 99:int))) (block 20:int))
```

```hir
;; hir -O1 fn=branchEqStr
fn branchEqStr (s1:obj, s2:obj) -> int {nothrow commutative unique}
  (if (==:bool var(s1) var(s2)) (if (==:bool var(s1) var(s2)) 10:int 99:int) 20:int)
```

```hir
;; hir -O2 fn=branchEqStr
fn branchEqStr (s1:obj, s2:obj) -> int {nothrow commutative unique}
  (if (==:bool var(s1) var(s2)) 10:int 20:int)
```

## Cross-statement conversion, widening chain, and box/unbox elimination

```babble
# skip interpreter-lean: unsupported: type byte
def convChain = fn (b: byte, x: int): double -> (
    def s: short = b
    def i: int = s
    def l: long = i
    def d: double = l
    def boxed: any = x
    def back: int = boxed as int
    d + double(back)
)
assert(convChain(byte(5), 7) == 12.0)
```

```hir
;; hir -O0 fn=convChain
fn convChain (b:byte, x:int) -> double {pure unique}
  (def s (widen[short] var(b)))
  (def i (widen[int] var(s)))
  (def l (widen[long] var(i)))
  (def d (widen[double] var(l)))
  (def boxed (box var(x)))
  (def back (as var(boxed) int|int|))
  (+:double var(d) (proven-convert[double] var(back)))
```

```hir
;; hir -O1 fn=convChain
fn convChain (b:byte, x:int) -> double {pure unique}
  (def s (widen[short] var(b)))
  (def i (widen[int] var(s)))
  (def l (widen[long] var(i)))
  (def d (widen[double] var(l)))
  (def boxed (box var(x)))
  (def back (as var(boxed) int|int|))
  (+:double var(d) (proven-convert[double] var(back)))
```

```hir
;; hir -O2 fn=convChain
fn convChain (b:byte, x:int) -> double {pure unique}
  (def l (widen[long] var(b)))
  (def d (widen[double] var(l)))
  (+:double var(d) (proven-convert[double] var(x)))
```

## Cascading int and bool constant folding after algebraic identities

```babble
# skip babblebabble: expects front-end warnings
def cascadeInt = fn (x: int, p: bool): int -> (
    def a = ~(x ^ ~x) + ((x - x) << 2) + ((x - x) >> 2) + ((x - x) >>> 2)
    def b = ((x - x) // 3) + (if (p == p) ^ (p != p) then (7) else (0))
    a + b
)
assert(cascadeInt(9, true) == 7)
```

```diagnostic
warning[W0013]: Identical operands on '-' ('x')
  --> <input>:2:27
   |
 2 |     def a = ~(x ^ ~x) + ((x - x) << 2) + ((x - x) >> 2) + ((x - x) >>> 2)
   |                           ^^^^^ both operands of '-' are identical

warning[W0013]: Identical operands on '-' ('x')
  --> <input>:2:44
   |
 2 |     def a = ~(x ^ ~x) + ((x - x) << 2) + ((x - x) >> 2) + ((x - x) >>> 2)
   |                                            ^^^^^ both operands of '-' are identical

warning[W0013]: Identical operands on '-' ('x')
  --> <input>:2:61
   |
 2 |     def a = ~(x ^ ~x) + ((x - x) << 2) + ((x - x) >> 2) + ((x - x) >>> 2)
   |                                                             ^^^^^ both operands of '-' are identical

warning[W0013]: Identical operands on '-' ('x')
  --> <input>:3:15
   |
 3 |     def b = ((x - x) // 3) + (if (p == p) ^ (p != p) then (7) else (0))
   |               ^^^^^ both operands of '-' are identical

warning[W0013]: Self-comparison using '==' ('p')
  --> <input>:3:35
   |
 3 |     def b = ((x - x) // 3) + (if (p == p) ^ (p != p) then (7) else (0))
   |                                   ^^^^^^ both sides of '==' are identical

warning[W0013]: Self-comparison using '!=' ('p')
  --> <input>:3:46
   |
 3 |     def b = ((x - x) // 3) + (if (p == p) ^ (p != p) then (7) else (0))
   |                                              ^^^^^^ both sides of '!=' are identical
```

```hir
;; hir -O0 fn=cascadeInt
fn cascadeInt (x:int, p:bool) -> int {nothrow unique}
  (def a (+:int (+:int (+:int (bitnot (^:int var(x) (bitnot var(x)))) (<<:int (-:int var(x) var(x)) 2:int)) (>>:int (-:int var(x) var(x)) 2:int)) (>>>:int (-:int var(x) var(x)) 2:int)))
  (def b (+:int (//:int (-:int var(x) var(x)) 3:int) (if (^:bool (==:bool var(p) var(p)) (!=:bool var(p) var(p))) (block 7:int) (block 0:int))))
  (+:int var(a) var(b))
```

```hir
;; hir -O1 fn=cascadeInt
fn cascadeInt (x:int, p:bool) -> int {nothrow unique}
  7:int
```

```hir
;; hir -O2 fn=cascadeInt
fn cascadeInt (x:int, p:bool) -> int {nothrow unique}
  7:int
```

## Cascading long bitwise, shift, and division constant folding

```babble
# skip babblebabble: expects front-end warnings
def cascadeLong = fn (y: long): long -> (
    ~(y ^ ~y) + ((y - y) & 3L) + ((y - y) | 5L) + ((y - y) ^ 6L) +
        ((y - y) << 2) + ((y - y) >> 2) + ((y - y) >>> 2) +
        ((y - y) // 3L) + ((y - y) % 3L)
)
assert(cascadeLong(11L) == 11L)
```

```diagnostic
warning[W0013]: Identical operands on '-' ('y')
  --> <input>:2:19
   |
 2 |     ~(y ^ ~y) + ((y - y) & 3L) + ((y - y) | 5L) + ((y - y) ^ 6L) +
   |                   ^^^^^ both operands of '-' are identical

warning[W0013]: Identical operands on '-' ('y')
  --> <input>:2:36
   |
 2 |     ~(y ^ ~y) + ((y - y) & 3L) + ((y - y) | 5L) + ((y - y) ^ 6L) +
   |                                    ^^^^^ both operands of '-' are identical

warning[W0013]: Identical operands on '-' ('y')
  --> <input>:2:53
   |
 2 |     ~(y ^ ~y) + ((y - y) & 3L) + ((y - y) | 5L) + ((y - y) ^ 6L) +
   |                                                     ^^^^^ both operands of '-' are identical

warning[W0013]: Identical operands on '-' ('y')
  --> <input>:3:11
   |
 3 |         ((y - y) << 2) + ((y - y) >> 2) + ((y - y) >>> 2) +
   |           ^^^^^ both operands of '-' are identical

warning[W0013]: Identical operands on '-' ('y')
  --> <input>:3:28
   |
 3 |         ((y - y) << 2) + ((y - y) >> 2) + ((y - y) >>> 2) +
   |                            ^^^^^ both operands of '-' are identical

warning[W0013]: Identical operands on '-' ('y')
  --> <input>:3:45
   |
 3 |         ((y - y) << 2) + ((y - y) >> 2) + ((y - y) >>> 2) +
   |                                             ^^^^^ both operands of '-' are identical

warning[W0013]: Identical operands on '-' ('y')
  --> <input>:4:11
   |
 4 |         ((y - y) // 3L) + ((y - y) % 3L)
   |           ^^^^^ both operands of '-' are identical

warning[W0013]: Identical operands on '-' ('y')
  --> <input>:4:29
   |
 4 |         ((y - y) // 3L) + ((y - y) % 3L)
   |                             ^^^^^ both operands of '-' are identical
```

```hir
;; hir -O0 fn=cascadeLong
fn cascadeLong (y:long) -> long {nothrow unique}
  (+:long (+:long (+:long (+:long (+:long (+:long (+:long (+:long (bitnot (^:long var(y) (bitnot var(y)))) (&:long (-:long var(y) var(y)) 3:long)) (|:long (-:long var(y) var(y)) 5:long)) (^:long (-:long var(y) var(y)) 6:long)) (<<:long (-:long var(y) var(y)) 2:int)) (>>:long (-:long var(y) var(y)) 2:int)) (>>>:long (-:long var(y) var(y)) 2:int)) (//:long (-:long var(y) var(y)) 3:long)) (%:long (-:long var(y) var(y)) 3:long))
```

```hir
;; hir -O1 fn=cascadeLong
fn cascadeLong (y:long) -> long {nothrow unique}
  11:long
```

```hir
;; hir -O2 fn=cascadeLong
fn cascadeLong (y:long) -> long {nothrow unique}
  11:long
```

## Narrow-origin factor cancellation and constant-pair difference folding

```babble
# skip interpreter-lean: unsupported: type short
def narrowMulDiv = fn (s: short, n: int, nz: int): long -> (
    def a: int = (s * 6) // 6
    def b: long = (n * 10L) // 10L
    def c: int = ((n + 5) + -5) + ((n + 5) - 5) + ((5 - n) - 5)
    def d: int = if nz != 0 then (0 // nz) else (0)
    a + b + c + d
)
assert(narrowMulDiv(short(-7), 12, 3) == 17L)
```

```hir
;; hir -O0 fn=narrowMulDiv
fn narrowMulDiv (s:short, n:int, nz:int) -> long {nothrow unique}
  (def a (//:int (*:int (convert[int] var(s)) 6:int) 6:int))
  (def b (//:long (*:long (convert[long] var(n)) 10:long) 10:long))
  (def c (+:int (+:int (+:int (+:int var(n) 5:int) -5:int) (-:int (+:int var(n) 5:int) 5:int)) (-:int (-:int 5:int var(n)) 5:int)))
  (def d (if (!=:bool var(nz) 0:int) (block (//:int 0:int var(nz))) (block 0:int)))
  (+:long (+:long (+:long (convert[long] var(a)) var(b)) (convert[long] var(c))) (convert[long] var(d)))
```

```hir
;; hir -O1 fn=narrowMulDiv
fn narrowMulDiv (s:short, n:int, nz:int) -> long {nothrow unique}
  (def a (convert[int] var(s)))
  (def b (convert[long] var(n)))
  (def c var(n))
  (def d (if (!=:bool var(nz) 0:int) (//:int 0:int var(nz)) 0:int))
  (+:long (+:long (+:long (convert[long] var(a)) var(b)) (convert[long] var(c))) (convert[long] var(d)))
```

```hir
;; hir -O2 fn=narrowMulDiv
fn narrowMulDiv (s:short, n:int, nz:int) -> long {nothrow unique}
  (def b (convert[long] var(n)))
  (+:long (+:long (convert[long] var(s)) var(b)) var(b))
```

## Cross-statement arithmetic `convert` widening chain collapse

```babble
# skip interpreter-lean: unsupported: type byte
def convStep = fn (b: byte, s: short): double -> (
    def bi = b + 0
    def bl = bi + 0L
    def si = s + 0
    def sd = si + 0.0
    bl + sd
)
assert(convStep(byte(3), short(4)) == 7.0)
```

```hir
;; hir -O0 fn=convStep
fn convStep (b:byte, s:short) -> double {nothrow unique}
  (def bi (+:int (convert[int] var(b)) 0:int))
  (def bl (+:long (convert[long] var(bi)) 0:long))
  (def si (+:int (convert[int] var(s)) 0:int))
  (def sd (+:double (convert[double] var(si)) 0.0:double))
  (+:double (convert[double] var(bl)) var(sd))
```

```hir
;; hir -O1 fn=convStep
fn convStep (b:byte, s:short) -> double {nothrow unique}
  (def bi (convert[int] var(b)))
  (def bl (convert[long] var(bi)))
  (def si (convert[int] var(s)))
  (def sd (+:double (convert[double] var(si)) 0.0:double))
  (+:double (convert[double] var(bl)) var(sd))
```

```hir
;; hir -O2 fn=convStep
fn convStep (b:byte, s:short) -> double {nothrow unique}
  (def bl (convert[long] var(b)))
  (def sd (+:double (convert[double] var(s)) 0.0:double))
  (+:double (convert[double] var(bl)) var(sd))
```
