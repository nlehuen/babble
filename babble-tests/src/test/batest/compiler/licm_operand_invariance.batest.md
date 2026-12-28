# LICM Operand Invariance, Blocks, Casts, and Overloads

References: BIP014-I2, org.babblelang.opt.hir.HirLicmPass, org.babblelang.opt.HirPurity
try/finally prevents InlinePass from inlining in round 1 while HirPurity still sees pure/nothrow bodies

```babble
# babble preamble
def bigInt = fn nothrow (x: int): int -> (try (x) finally ())
def bigSink = fn nothrow (x: double): double -> (try (x) finally ())
```

## HirPurity.collectModifiedVars: SelfRecurseCall and nested while inside a while loop

```babble
def recWhile = fn (n: int): int -> (
  var i = 0; var s = 0
  while i < 1 do (
    var j = 0; while j < 2 do (j += 1)
    if n > 0 then (s += recurse(n - 1) + 1); s += j; i += 1
  )
  s
)
assert(recWhile(2) == 8)
```

```hir
;; hir -O0 fn=recWhile
fn recWhile (n:int) -> int {nothrow unique}
  (def i 0:int)
  (def s 0:int)
  (while (<:bool var(i) 1:int)
    (block
      (def j 0:int)
      (while (<:bool var(j) 2:int)
        (block (set j += 1:int)))
      (if (>:bool var(n) 0:int) (box (block (set s += (+:int (self-recurse recWhile (-:int var(n) 1:int)) 1:int)))))
      (set s += var(j))
      (set i += 1:int)))
  var(s)
```

```hir
;; hir -O1 fn=recWhile
fn recWhile (n:int) -> int {nothrow unique}
  (def i 0:int)
  (def s 0:int)
  (while (<:bool var(i) 1:int)
    (block
      (def j 0:int)
      (while (<:bool var(j) 2:int)
        (set j += 1:int))
      (if (>:bool var(n) 0:int) (box (set s += (+:int (self-recurse recWhile (-:int var(n) 1:int)) 1:int))))
      (set s += var(j))
      (set i += 1:int)))
  var(s)
```

```hir
;; hir -O2 fn=recWhile
fn recWhile (n:int) -> int {nothrow unique}
  (def i 0:int)
  (def s 0:int)
  (while (<:bool var(i) 1:int)
    (block
      (def j 0:int)
      (while (<:bool var(j) 2:int)
        (set j += 1:int))
      (if (>:bool var(n) 0:int) (box (set s += (+:int (self-recurse recWhile (-:int var(n) 1:int)) 1:int))))
      (set s += var(j))
      (set i 1:int)))
  var(s)
```

## HirLicmPass.checkOperandsInvariant & HirPurity.isDeterministic: Logic, Unary.NOT, Block, and ArrayOp.SIZE

```babble
# skip interpreter-lean: unsupported: 'array'
def bigBool = fn nothrow (b: bool): int -> (def r = if b then (1) else (0); try (r) finally ())
def run = fn (f: bool, i: int, arr: shared array of int): int -> (
  var a = 0; var k = 0
  while k < 2 do (
    a += bigBool(f and (i > 0)) + bigBool(not f) + bigInt((discard(i + 1); i + 2)) + bigInt(arr.size()); k += 1
  ); a
)
assert(run(true, 3, freeze(array.of(1, 2))) == 16)
```

```hir
;; hir -O0 fn=run
fn run (f:bool, i:int, arr:obj) -> int {nothrow unique}
  (def a 0:int)
  (def k 0:int)
  (while (<:bool var(k) 2:int)
    (block
      (set a += (+:int (+:int (+:int (call-fn bigBool (and var(f) (>:bool var(i) 0:int))) (call-fn bigBool (not var(f)))) (call-fn bigInt (block
                (call name(discard) (+:int var(i) 1:int))
                (+:int var(i) 2:int)))) (call-fn bigInt (array-op SIZE var(arr)))))
      (set k += 1:int)))
  var(a)
```

```hir
;; hir -O1 fn=run
fn run (f:bool, i:int, arr:obj) -> int {nothrow unique}
  (def a 0:int)
  (def k 0:int)
  (block
    (def $licm0 (+:int (+:int (+:int (block
              (def b#1 (and var(f) (>:bool var(i) 0:int)))
              (def r#1 (if var(b#1) 1:int 0:int))
              var(r#1)) (block
              (def b#2 (not var(f)))
              (def r#2 (if var(b#2) 1:int 0:int))
              var(r#2))) (block
            (def x#1 (+:int var(i) 2:int))
            var(x#1))) (block
          (def x#2 (array-op SIZE var(arr)))
          var(x#2))))
    (while (<:bool var(k) 2:int)
      (block
        (set a += var($licm0))
        (set k += 1:int))))
  var(a)
```

```hir
;; hir -O2 fn=run
fn run (f:bool, i:int, arr:obj) -> int {nothrow unique}
  (def a 0:int)
  (def k 0:int)
  (block
    (def $licm0 (+:int (+:int (+:int (block
              (def b#1 (and var(f) (>:bool var(i) 0:int)))
              (def r#1 (if var(b#1) 1:int 0:int))
              var(r#1)) (block
              (def b#2 (not var(f)))
              (def r#2 (if var(b#2) 1:int 0:int))
              var(r#2))) (block
            (def x#1 (+:int var(i) 2:int))
            var(x#1))) (block
          (def x#2 (array-op SIZE var(arr)))
          var(x#2))))
    (while (<:bool var(k) 2:int)
      (block
        (set a += var($licm0))
        (set k += 1:int))))
  var(a)
```

## HirLicmPass.checkOperandsInvariant: Block with declaredVars, As (checked & unchecked), NameRead, and Const...

```babble
# skip interpreter-lean: unsupported: type byte
def topRO = 4
def run = fn (b: byte, raw: any): double -> (
  var a = 0.0; var k = 0
  while k < 2 do (
    a += bigSink(b as double) + double(bigInt(topRO) + bigInt((def t = int(b); t)) + bigInt(raw as int) + "  hi  ".trim().length()); k += 1
  ); a
)
assert(run(byte(2), 3) == 26.0)
```

```hir
;; hir -O0 fn=run
fn run (b:byte, raw:obj) -> double {pure unique}
  (def a 0.0:double)
  (def k 0:int)
  (while (<:bool var(k) 2:int)
    (block
      (set a += (+:double (call-fn bigSink (as var(b) double|double|)) (proven-convert[double] (+:int (+:int (+:int (call-fn bigInt name(topRO)) (call-fn bigInt (block
                      (def t (proven-convert[int] var(b)))
                      var(t)))) (call-fn bigInt (as var(raw) int|int|))) (jcall String.length (jcall String.trim "  hi  "))))))
      (set k += 1:int)))
  var(a)
```

```hir
;; hir -O1 fn=run
fn run (b:byte, raw:obj) -> double {pure unique}
  (def a 0.0:double)
  (def k 0:int)
  (block
    (def $licm0 (+:int (block
          (def x#1
            (block
              (def t (proven-convert[int] var(b)))
              var(t)))
          var(x#1)) 4:int))
    (while (<:bool var(k) 2:int)
      (block
        (set a += (+:double (block
              (def x#2 (as var(b) double|double|))
              var(x#2)) (proven-convert[double] (+:int (+:int var($licm0) (block
                    (def x#3 (as var(raw) int|int|))
                    var(x#3))) 2:int))))
        (set k += 1:int))))
  var(a)
```

```hir
;; hir -O2 fn=run
fn run (b:byte, raw:obj) -> double {pure unique}
  (def a 0.0:double)
  (def k 0:int)
  (block
    (def $licm0 (+:int 4:int (block
          (def x#1
            (block
              (def t (proven-convert[int] var(b)))
              var(t)))
          var(x#1))))
    (while (<:bool var(k) 2:int)
      (block
        (set a += (+:double (block
              (def x#2 (as var(b) double|double|))
              var(x#2)) (proven-convert[double] (+:int (+:int var($licm0) (block
                    (def x#3 (as var(raw) int|int|))
                    var(x#3))) 2:int))))
        (set k += 1:int))))
  var(a)
```

## HirLicmPass: local non-capturing fn (DirectBabbleCall with VarRead callee) and non-value class ThisFieldGet

```babble
def C = class (def v: int) (
  def run = fn (n: int): int -> (
    def loc = fn nothrow (x: int): int -> (try (x + 1) finally ())
    var a = 0; var k = 0
    while k < n do (a += loc(n) + this.v; k += 1); a
  )
)
assert(C(3).run(2) == 12)
```

```hir
;; hir -O0 fn=C.run
fn C.run (n:int) -> int {nothrow unique}
  (def loc (fn-ref loc))
  (def a 0:int)
  (def k 0:int)
  (while (<:bool var(k) var(n))
    (block
      (set a += (+:int (call-fn loc var(n)) (get-this-field v)))
      (set k += 1:int)))
  var(a)
```

```hir
;; hir -O1 fn=C.run
fn C.run (n:int) -> int {nothrow unique}
  (def a 0:int)
  (def k 0:int)
  (block
    (def $licm0 (+:int (+:int var(n) 1:int) (get-this-field v)))
    (while (<:bool var(k) var(n))
      (block
        (set a += var($licm0))
        (set k += 1:int))))
  var(a)
```

```hir
;; hir -O2 fn=C.run
fn C.run (n:int) -> int {nothrow unique}
  (def a 0:int)
  (def k 0:int)
  (block
    (def $licm0 (+:int (+:int var(n) 1:int) (get-this-field v)))
    (while (<:bool var(k) var(n))
      (block
        (set a += var($licm0))
        (set k += 1:int))))
  var(a)
```

## LICM / HirPurity: loop-invariant as, TypeApply, array.size(), and pure overloaded helper

```babble
# skip interpreter-lean: unsupported: 'overload'
def id of T = fn (x: T): int -> (1)
def ov = overload (fn (a: int): int -> (a + 1), fn (a: int, b: int): int -> (a + b))
def run = fn (x: any, arr: array of int): int -> (
  var i = 0; var acc = 0
  while i < 4 do (acc += (x as int) + (id of int)(x as int) + arr.size() + ov(2) + ov(1, 2); i += 1); acc
)
assert(run(5, array.of(10, 20, 30)) == 60)
```

```hir
;; hir -O0 fn=run
fn run (x:obj, arr:obj) -> int {pure unique}
  (def i 0:int)
  (def acc 0:int)
  (while (<:bool var(i) 4:int)
    (block
      (set acc += (+:int (+:int (+:int (+:int (as var(x) int|int|) (call (type-apply name(id)) (as var(x) int|int|))) (array-op SIZE var(arr))) (call-fn ov#1 2:int)) (call-fn ov#2 1:int 2:int)))
      (set i += 1:int)))
  var(acc)
```

```hir
;; hir -O1 fn=run
fn run (x:obj, arr:obj) -> int {pure unique}
  (def i 0:int)
  (def acc 0:int)
  (block
    (def $licm0 (array-op SIZE var(arr)))
    (while (<:bool var(i) 4:int)
      (block
        (set acc += (+:int (+:int (+:int (as var(x) int|int|) (call (type-apply name(id)) (as var(x) int|int|))) var($licm0)) 6:int))
        (set i += 1:int))))
  var(acc)
```

```hir
;; hir -O2 fn=run
fn run (x:obj, arr:obj) -> int {pure unique}
  (def i 0:int)
  (def acc 0:int)
  (block
    (def $licm0 (array-op SIZE var(arr)))
    (while (<:bool var(i) 4:int)
      (block
        (set acc += (+:int (+:int (+:int (as var(x) int|int|) (call (type-apply name(id)) (as var(x) int|int|))) var($licm0)) 6:int))
        (set i += 1:int))))
  var(acc)
```

## LICM hoists pure loop-invariant `Block` with local `def`s and `DirectStaticMethodCall`

```babble
def M = record (k: int) static (
    def f = fn (x: int): int -> (if x < 0 then (return 0); x * x + 1)
)
def run = fn (x: int, n: int): int -> (
    var i = 0; var acc = 0
    while i < n do (
        acc += (def t = x * 2 + 1; t * t + t) + M.f(x)
        i += 1
    )
    acc
)
assert(run(3, 4) == 264 and run(3, 0) == 0)
```

```hir
;; hir -O0 fn=run
fn run (x:int, n:int) -> int {nothrow unique}
  (def i 0:int)
  (def acc 0:int)
  (while (<:bool var(i) var(n))
    (block
      (set acc += (+:int (block
            (def t (+:int (*:int var(x) 2:int) 1:int))
            (+:int (*:int var(t) var(t)) var(t))) (call-static name(M).f f var(x))))
      (set i += 1:int)))
  var(acc)
```

```hir
;; hir -O1 fn=run
fn run (x:int, n:int) -> int {nothrow unique}
  (def i 0:int)
  (def acc 0:int)
  (block
    (def $licm0 (+:int (block
          (def t (+:int (*:int var(x) 2:int) 1:int))
          (+:int (*:int var(t) var(t)) var(t))) (call-static name(M).f f var(x))))
    (while (<:bool var(i) var(n))
      (block
        (set acc += var($licm0))
        (set i += 1:int))))
  var(acc)
```

```hir
;; hir -O2 fn=run
fn run (x:int, n:int) -> int {nothrow unique}
  (def i 0:int)
  (def acc 0:int)
  (block
    (def $licm0 (+:int (block
          (def t (+:int (*:int var(x) 2:int) 1:int))
          (+:int (*:int var(t) var(t)) var(t))) (call-static name(M).f f var(x))))
    (while (<:bool var(i) var(n))
      (block
        (set acc += var($licm0))
        (set i += 1:int))))
  var(acc)
```

## LICM rejects `Block` with mutated, captured, or guarded-throwing local `def`

```babble
def run = fn (d: int, n: int): int -> (
    var i = 0; var acc = 0
    while i < n do (
        def m = (var v = d; v = v + 1; v * 2)
        def c = (def z = d + 1; def f = fn (): int -> (z); f())
        def g = if d != 0 then (def q = 10 // d; q + 1) else (0)
        acc += m + c + g; i += 1
    )
    acc
)
assert(run(0, 0) == 0 and run(2, 3) == 45)
```

```hir
;; hir -O0 fn=run
fn run (d:int, n:int) -> int {nothrow unique}
  (def i 0:int)
  (def acc 0:int)
  (while (<:bool var(i) var(n))
    (block
      (def m
        (block
          (def v var(d))
          (set v (+:int var(v) 1:int))
          (*:int var(v) 2:int)))
      (def c
        (block
          (def z (+:int var(d) 1:int))
          (def f (fn-ref f))
          (call-fn f)))
      (def g
        (if (!=:bool var(d) 0:int)
          (block
            (def q (//:int 10:int var(d)))
            (+:int var(q) 1:int))
          (block 0:int)))
      (set acc += (+:int (+:int var(m) var(c)) var(g)))
      (set i += 1:int)))
  var(acc)
```

```hir
;; hir -O1 fn=run
fn run (d:int, n:int) -> int {nothrow unique}
  (def i 0:int)
  (def acc 0:int)
  (while (<:bool var(i) var(n))
    (block
      (def m
        (block
          (def v var(d))
          (set v (+:int var(v) 1:int))
          (*:int var(v) 2:int)))
      (def c
        (block
          (def z (+:int var(d) 1:int))
          (def f (fn-ref f))
          (call-fn f)))
      (def g
        (if (!=:bool var(d) 0:int)
          (block
            (def q (//:int 10:int var(d)))
            (+:int var(q) 1:int))
          0:int))
      (set acc += (+:int (+:int var(m) var(c)) var(g)))
      (set i += 1:int)))
  var(acc)
```

```hir
;; hir -O2 fn=run
fn run (d:int, n:int) -> int {nothrow unique}
  (def i 0:int)
  (def acc 0:int)
  (while (<:bool var(i) var(n))
    (block
      (def m
        (block
          (set v (+:int var(d) 1:int))
          (*:int var(v) 2:int)))
      (def c
        (block
          (def z (+:int var(d) 1:int))
          (def f (fn-ref f))
          (call-fn f)))
      (def g
        (if (!=:bool var(d) 0:int)
          (block
            (def q (//:int 10:int var(d)))
            (+:int var(q) 1:int))
          0:int))
      (set acc += (+:int (+:int var(m) var(c)) var(g)))
      (set i += 1:int)))
  var(acc)
```
