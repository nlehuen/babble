# LICM Receiver Purity, Frozen Fields, and Method Calls

References: BIP014-I2, org.babblelang.opt.hir.HirLicmPass, org.babblelang.opt.HirPurity
try/finally prevents InlinePass from inlining in round 1 while HirPurity still sees pure/nothrow bodies

```babble
# babble preamble
def bigInt = fn nothrow (x: int): int -> (try (x) finally ())
def bigSink = fn nothrow (x: double): double -> (try (x) finally ())
```

## LICM in for-loop (Logic, DIV, Block) and DCE of unused MakeOverloadSet

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: unsupported: 'overload'
def run = fn (a: int, b: int, flag: bool, xs: list of int): double -> (
  def unusedOv = overload (fn (n: int): int -> (n + 1), fn (s: string): int -> (s.length()))
  var acc = 0.0
  for e in xs do (if flag and (a > 0) then (acc += (a / b) + (a + b) + e))
  acc
)
assert(run(10, 2, true, list(1, 2, 3)) == 57.0)
```

```diagnostic
warning[W0019]: Unused function 'unusedOv'
  --> <input>:4:3
   |
 4 |   def unusedOv = overload (fn (n: int): int -> (n + 1), fn (s: string): int -> (s.length()))
   |   ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^ function is never called or referenced
   |
   = help: remove the unused function or prefix its name with '_'
```

```hir
;; hir -O0 fn=run
fn run (a:int, b:int, flag:bool, xs:obj) -> double {pure unique}
  (def unusedOv (overload (fn-ref unusedOv#1) (fn-ref unusedOv#2)))
  (def acc 0.0:double)
  (for e in var(xs)
    (block
      (if (and var(flag) (>:bool var(a) 0:int)) (box (block (set acc += (+:double (+:double (/:double (convert[double] var(a)) (convert[double] var(b))) (convert[double] (+:int var(a) var(b)))) (convert[double] var(e)))))))))
  var(acc)
```

```hir
;; hir -O1 fn=run
fn run (a:int, b:int, flag:bool, xs:obj) -> double {pure unique}
  (def acc 0.0:double)
  (block
    (def $licm0 (+:double (/:double (convert[double] var(a)) (convert[double] var(b))) (convert[double] (+:int var(a) var(b)))))
    (for e in var(xs)
      (block
        (if (and var(flag) (>:bool var(a) 0:int)) (box (set acc += (+:double var($licm0) (convert[double] var(e)))))))))
  var(acc)
```

```hir
;; hir -O2 fn=run
fn run (a:int, b:int, flag:bool, xs:obj) -> double {pure unique}
  (def acc 0.0:double)
  (block
    (def $licm0 (+:double (/:double (convert[double] var(a)) (convert[double] var(b))) (convert[double] (+:int var(a) var(b)))))
    (for e in var(xs)
      (block
        (if (and var(flag) (>:bool var(a) 0:int)) (box (set acc += (+:double var($licm0) (convert[double] var(e)))))))))
  var(acc)
```

## HirPurity.isDeterministic: loop-invariant non-static String.length, If, FunctionRef, CoreCollectionRef

```babble
# skip interpreter-lean: unsupported: 'list'
def useRef = fn nothrow (f: fn nothrow (int): int, _c: any): int -> (return f(1); 0)
def run = fn (s: string, flag: bool, n: int): int -> (
  var i = 0; var acc = 0
  while i < n do (
    acc += s.length() + (if flag then (1) else (2)) + useRef(fn nothrow (x: int): int -> (x + 1), list)
    i += 1
  )
  acc
)
assert(run("abc", true, 3) == 18)
```

```diagnostic
warning[W0015]: Unreachable statement after diverging control flow
  --> <input>:3:83
   |
 3 | def useRef = fn nothrow (f: fn nothrow (int): int, _c: any): int -> (return f(1); 0)
   |                                                                                   ^ never executed
```

```hir
;; hir -O0 fn=run
fn run (s:obj, flag:bool, n:int) -> int {nothrow unique}
  (def i 0:int)
  (def acc 0:int)
  (while (<:bool var(i) var(n))
    (block
      (set acc += (+:int (+:int (jcall String.length var(s)) (if var(flag) (block 1:int) (block 2:int))) (call-fn useRef (fn-ref <anon#0>) core-col(list))))
      (set i += 1:int)))
  var(acc)
```

```hir
;; hir -O1 fn=run
fn run (s:obj, flag:bool, n:int) -> int {nothrow unique}
  (def i 0:int)
  (def acc 0:int)
  (block
    (def $licm0 (jcall String.length var(s)))
    (while (<:bool var(i) var(n))
      (block
        (set acc += (+:int (+:int var($licm0) (if var(flag) 1:int 2:int)) (+:int 1:int 1:int)))
        (set i += 1:int))))
  var(acc)
```

```hir
;; hir -O2 fn=run
fn run (s:obj, flag:bool, n:int) -> int {nothrow unique}
  (def i 0:int)
  (def acc 0:int)
  (block
    (def $licm0 (jcall String.length var(s)))
    (while (<:bool var(i) var(n))
      (block
        (set acc += (+:int (+:int var($licm0) (if var(flag) 1:int 2:int)) 2:int))
        (set i += 1:int))))
  var(acc)
```

## HirEGraphSimplifyPass: byte/short constant widening and char/bool comparisons

```babble
# skip interpreter-lean: unsupported: char literal
def run = fn (p: byte): bool -> (
  def s: short = if true then (byte(3)) else (p)
  def c1 = 'a' < 'b' and 'a' <= 'a' and 'b' > 'a' and 'b' >= 'b' and 'a' != 'b'
  def b1 = (true == true) and (true != false) and not (false == true)
  s == short(3) and c1 and b1
)
assert(run(byte(1)))
```

```hir
;; hir -O0 fn=run
fn run (p:byte) -> bool {pure unique}
  (def s (if true:bool (widen[short] (block (convert.checked[byte] 3:int))) (widen[short] (block var(p)))))
  (def c1 (and (and (and (and (<:bool 'a' 'b') (<=:bool 'a' 'a')) (>:bool 'b' 'a')) (>=:bool 'b' 'b')) (!=:bool 'a' 'b')))
  (def b1 (and (and (==:bool true:bool true:bool) (!=:bool true:bool false:bool)) (not (==:bool false:bool true:bool))))
  (and (and (==:bool var(s) (convert.checked[short] 3:int)) var(c1)) var(b1))
```

```hir
;; hir -O1 fn=run
fn run (p:byte) -> bool {nothrow unique}
  true:bool
```

```hir
;; hir -O2 fn=run
fn run (p:byte) -> bool {nothrow unique}
  true:bool
```

## Canonical HIR golden: loop-invariant Math.cos hoisted to preheader (-O0 vs -O1)

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: stuck: No such name: java
# skip wasm: not portable: java.lang.Math.cos
def sumScaled = fn (n: int, angle: double): double -> (
    var i = 0
    var acc = 0.0
    while i < n do (
        acc += java.lang.Math.cos(angle) * 2.0
        i += 1
    )
    acc
)
assert(sumScaled(4, 0.0) == 8.0)
```

```hir
;; hir -O0 fn=sumScaled
fn sumScaled (n:int, angle:double) -> double {nothrow unique}
  (def i 0:int)
  (def acc 0.0:double)
  (while (<:bool var(i) var(n))
    (block
      (set acc += (*:double (jcall Math.cos var(angle)) 2.0:double))
      (set i += 1:int)))
  var(acc)
```

```hir
;; hir -O1 fn=sumScaled
fn sumScaled (n:int, angle:double) -> double {nothrow unique}
  (def i 0:int)
  (def acc 0.0:double)
  (block
    (def $licm0 (*:double (jcall Math.cos var(angle)) 2.0:double))
    (while (<:bool var(i) var(n))
      (block
        (set acc += var($licm0))
        (set i += 1:int))))
  var(acc)
```

```hir
;; hir -O2 fn=sumScaled
fn sumScaled (n:int, angle:double) -> double {nothrow unique}
  (def i 0:int)
  (def acc 0.0:double)
  (block
    (def $licm0 (*:double (jcall Math.cos var(angle)) 2.0:double))
    (while (<:bool var(i) var(n))
      (block
        (set acc += var($licm0))
        (set i += 1:int))))
  var(acc)
```

## HirLicmPass: frozen class field read and unary negation

```babble
# skip interpreter-lean: stuck: No such name: freeze
def FC = class (def v: int)
def run = fn (n: int, fc: shared FC): int -> (
    var a = 0; var i = 0
    while i < n do (
        a += fc.v + (-fc.v) + 1
        i += 1
    ); a
)
assert(run(3, freeze(FC(5))) == 3)
```

```hir
;; hir -O0 fn=run
fn run (n:int, fc:obj) -> int {nothrow unique}
  (def a 0:int)
  (def i 0:int)
  (while (<:bool var(i) var(n))
    (block
      (set a += (+:int (+:int (get-field var(fc).v) (neg (get-field var(fc).v))) 1:int))
      (set i += 1:int)))
  var(a)
```

```hir
;; hir -O1 fn=run
fn run (n:int, fc:obj) -> int {nothrow unique}
  (def a 0:int)
  (def i 0:int)
  (block
    (def $licm0 (+:int (-:int (get-field var(fc).v) (get-field var(fc).v)) 1:int))
    (while (<:bool var(i) var(n))
      (block
        (set a += var($licm0))
        (set i += 1:int))))
  var(a)
```

```hir
;; hir -O2 fn=run
fn run (n:int, fc:obj) -> int {nothrow unique}
  (def a 0:int)
  (def i 0:int)
  (while (<:bool var(i) var(n))
    (block
      (set a += 1:int)
      (set i += 1:int)))
  var(a)
```

## HirLicmPass: captured this (cell ThisRef) and immediately-invoked FunctionRef callee

```babble
def CR = record (x: int) (
    def run = fn (n: int): int -> (
        def cap = fn (): int -> (this.x)
        var a = 0; var i = 0
        while i < n do (
            a += this.x + (fn nothrow (k: int): int -> (try (k + 1) finally ()))(n)
            i += 1
        )
        a + cap()
    )
)
assert(CR(3).run(2) == 15)
```

```hir
;; hir -O0 fn=CR.run
fn CR.run (n:int) -> int {nothrow unique}
  (def cap (fn-ref cap))
  (def a 0:int)
  (def i 0:int)
  (while (<:bool var(i) var(n))
    (block
      (set a += (+:int (get-this-field x) (call-fn <anon#0> var(n))))
      (set i += 1:int)))
  (+:int var(a) (call-fn cap))
```

```hir
;; hir -O1 fn=CR.run
fn CR.run (n:int) -> int {nothrow unique}
  (def cap (fn-ref cap))
  (def a 0:int)
  (def i 0:int)
  (block
    (def $licm0 (+:int (get-this-field x) (+:int var(n) 1:int)))
    (while (<:bool var(i) var(n))
      (block
        (set a += var($licm0))
        (set i += 1:int))))
  (+:int var(a) (call-fn cap))
```

```hir
;; hir -O2 fn=CR.run
fn CR.run (n:int) -> int {nothrow unique}
  (def cap (fn-ref cap))
  (def a 0:int)
  (def i 0:int)
  (block
    (def $licm0 (+:int (get-this-field x) (+:int var(n) 1:int)))
    (while (<:bool var(i) var(n))
      (block
        (set a += var($licm0))
        (set i += 1:int))))
  (+:int var(a) (call-fn cap))
```
