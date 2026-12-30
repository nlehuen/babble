# LICM Loop Invariance, Module Exports, and Effect-Refined Callees

References: BIP014-I2, BIP096-I3, org.babblelang.opt.hir.HirLicmPass, org.babblelang.opt.hir.HirEffectRefinePass

```babble
# babble module=licm_edge_lib.ba
export def dynVal = (fn (x: int): int -> (try (x + 1) finally ()))(41)
export def addOne = fn nothrow (x: int): int -> (x + 1)
export def EBox = class (v: int) ( def get = fn nothrow (): int -> (v) )
export def dynBox = EBox(41)
```

## LICM Non-Terminating Tensor Call and View Transpose Operand

```babble
# skip babblebabble: has no tensor runtime
# skip interpreter-lean: unsupported: float, tensor, try/catch, and module imports
def mkInfT = fn (n: int): tensor of (float, 2) -> (
    if n == 999 then (recurse(n))
    try ((tensor of (float, 2)).full(float(n))) finally ()
)
def runTenInf = fn (t: tensor of (float, 2, 2), n: int): float -> (
    var s = 0.0f
    for i in 0..<2 do ( s += mkInfT(n).get(i) + t.transpose(0, 1).get(i, 0) )
    s
)
assert(runTenInf((tensor of (float, 2, 2)).full(1.0f), 2) == 6.0f)
```

```hir
;; hir -O0 fn=runTenInf
fn runTenInf (t:obj, n:int) -> float {pure unique}
  (def s 0.0:float)
  (for-range i ..< 0:int 2:int
    (block
      (set s += (+:float (tensor-op OP_GET (call-fn mkInfT var(n)) var(i)) (tensor-op OP_GET (tensor-op VIEW_TRANSPOSE var(t) 0:int 1:int) var(i) 0:int)))))
  var(s)
```

```hir
;; hir -O1 fn=runTenInf
fn runTenInf (t:obj, n:int) -> float {pure unique}
  (def s 0.0:float)
  (for-range i ..< 0:int 2:int
    (block
      (set s += (+:float (tensor-op OP_GET (call-fn mkInfT var(n)) var(i)) (tensor-op OP_GET (tensor-op VIEW_TRANSPOSE var(t) 0:int 1:int) var(i) 0:int)))))
  var(s)
```

```hir
;; hir -O2 fn=runTenInf
fn runTenInf (t:obj, n:int) -> float {pure unique}
  (def s 0.0:float)
  (for-range i ..< 0:int 2:int
    (block
      (set s += (+:float (tensor-op OP_GET (call-fn mkInfT var(n)) var(i)) (tensor-op OP_GET (tensor-op VIEW_TRANSPOSE var(t) 0:int 1:int) var(i) 0:int)))))
  var(s)
```

## LICM Captured This and Dynamic Module Export in Loop

```babble
# skip interpreter-lean: unsupported: float, tensor, try/catch, and module imports
def ex = import("licm_edge_lib.ba")
def CBox = class (x0: int) (
    def x = x0
    def run = fn (n: int): int -> (
        def _ = fn (): int -> (this.x); var s = 0
        for _ in 0..<n do (s += this.x + ex.dynBox.get())
        if n < 0 then (recurse(0)) else (s)
    )
)
assert(CBox(3).run(2) + CBox(1).run(1) == 130)
```

```hir
;; hir -O0 fn=CBox.run
fn CBox.run (n:int) -> int {nothrow unique}
  (def _#1 (fn-ref _))
  (def s 0:int)
  (for-range _#2 ..< 0:int var(n)
    (block
      (set s += (+:int (get-this-field x) (call-method (export name(ex).dynBox).get)))))
  (if (<:bool var(n) 0:int) (block (tail-call CBox.run 0:int)) (block var(s)))
```

```hir
;; hir -O1 fn=CBox.run
fn CBox.run (n:int) -> int {nothrow unique}
  (def s 0:int)
  (block
    (def $licm0 (get-this-field x))
    (for-range _ ..< 0:int var(n)
      (block
        (set s += (+:int var($licm0) (call-method (export name(ex).dynBox).get))))))
  (if (<:bool var(n) 0:int) (tail-call CBox.run 0:int) var(s))
```

```hir
;; hir -O2 fn=CBox.run
fn CBox.run (n:int) -> int {nothrow unique}
  (def s 0:int)
  (block
    (def $licm0 (get-this-field x))
    (for-range _ ..< 0:int var(n)
      (block
        (set s += (+:int var($licm0) (call-method (export name(ex).dynBox).get))))))
  (if (<:bool var(n) 0:int) (tail-call CBox.run 0:int) var(s))
```

## LICM Captured-Var Block, Non-Deterministic Block, and Cast in Loop

```babble
# skip interpreter-lean: unsupported: float, tensor, try/catch, and module imports
def pid = fn nothrow (x: int): int -> (try (x + 1) finally ())
def vfn = fn volatile (x: int): int -> (try (x + 1) finally ())
def runB = fn volatile (n: int, r: int | string): int -> (
    var s = 0
    for _ in 0..<n do (s += (def c = n; def _ = fn (): int -> (c); pid(n)) + vfn(n) + (r as int))
    if n < 0 then (recurse(0, r)) else (s)
)
assert(runB(2, 2) + runB(1, 3) == 23)
```

```hir
;; hir -O0 fn=runB
fn runB (n:int, r:obj) -> int {volatile unique}
  (def s 0:int)
  (for-range _#1 ..< 0:int var(n)
    (block
      (set s += (+:int (+:int (block
              (def c var(n))
              (def _#2 (fn-ref _))
              (call-fn pid var(n))) (call-fn vfn var(n))) (as var(r) int|int|)))))
  (if (<:bool var(n) 0:int) (block (tail-call runB 0:int var(r))) (block var(s)))
```

```hir
;; hir -O1 fn=runB
fn runB (n:int, r:obj) -> int {volatile unique}
  (def s 0:int)
  (block
    (def $licm0 (+:int var(n) 1:int))
    (for-range _ ..< 0:int var(n)
      (block
        (set s += (+:int (+:int (block
                (def c var(n))
                var($licm0)) (+:int var(n) 1:int)) (as var(r) int|int|))))))
  (if (<:bool var(n) 0:int) (tail-call runB 0:int var(r)) var(s))
```

```hir
;; hir -O2 fn=runB
fn runB (n:int, r:obj) -> int {volatile unique}
  (def s 0:int)
  (block
    (def $licm0 (+:int var(n) 1:int))
    (for-range _ ..< 0:int var(n)
      (block
        (set s += (+:int (+:int (block
                (def c var(n))
                var($licm0)) var($licm0)) (as var(r) int|int|))))))
  (if (<:bool var(n) 0:int) (tail-call runB 0:int var(r)) var(s))
```

## LICM and Determinism: This, Interface, Core, Module, Java Calls in Loop

```babble
# skip interpreter-lean: unsupported: float, tensor, try/catch, and module imports
def ex = import("licm_edge_lib.ba")
def J = interface (def m: fn (int): int)
def C = class (k: int) implements J (
    def m = fn (x: int): int -> (x + k)
    def run = fn (n: int, j: J): int -> (
        var s = 0; def a = array.of(1)
        for _ in 0..<n do (s += this.m(1) + j.m(1) + a.size() + ex.addOne(1) + "ab".length())
        try (s) finally ()
    )
)
assert(C(2).run(2, C(2)) == 22)
```

```hir
;; hir -O0 fn=C.run
fn C.run (n:int, j:obj) -> int {pure unique}
  (def s 0:int)
  (def a (array-new OF 1:int))
  (for-range _ ..< 0:int var(n)
    (block
      (set s += (+:int (+:int (+:int (+:int (call-method this.m 1:int) (call-iface var(j).m 1:int)) (array-op SIZE var(a))) (call-fn licm_edge_lib.ba#addOne 1:int)) (jcall String.length "ab")))))
  (try
    (block
      var(s))
    (finally))
```

```hir
;; hir -O1 fn=C.run
fn C.run (n:int, j:obj) -> int {pure unique}
  (def s 0:int)
  (def a (array-new OF 1:int))
  (block
    (def $licm0 (call-method this.m 1:int))
    (def $licm1 (array-op SIZE var(a)))
    (for-range _ ..< 0:int var(n)
      (block
        (set s += (+:int (+:int (+:int var($licm0) (call-method var(j).m 1:int)) var($licm1)) 4:int)))))
  var(s)
```

```hir
;; hir -O2 fn=C.run
fn C.run (n:int, j:obj) -> int {pure unique}
  (def s 0:int)
  (array-new OF 1:int)
  (block
    (def $licm0 (call-method this.m 1:int))
    (for-range _ ..< 0:int var(n)
      (block
        (set s += (+:int (+:int var($licm0) (call-method var(j).m 1:int)) 5:int)))))
  var(s)
```

## Effect Refine: External Call, Enum, Match, Throwable Catch, Recursive Finally

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: unsupported: float, tensor, try/catch, and module imports
def E = enum (def A; def B)
def p = fn (x: int): int -> (if x <= 0 then (1) else (recurse(x - 1)))
def refT = fn (n: int, e: E): int -> (
    var s = 0
    try (if n < 0 then (throw exception("e")); for i in 0..<n do (s += match e case E.A then (i) else (1)))
    catch _: java.lang.Throwable (s = -1) finally (s += p(1))
    s
)
assert(refT(-1, E.B) == 0)
```

```hir
;; hir -O0 fn=refT
fn refT (n:int, e:obj) -> int {nothrow unique}
  (def s 0:int)
  (try
    (block
      (if (<:bool var(n) 0:int) (block (throw (jnew BabbleException "e"))))
      (for-range i ..< 0:int var(n)
        (block
          (set s +=
            (match var(e)
              (case (babble-enum E.A#0) (block var(i)))
              (else (block 1:int)))))))
    (catch _:java|java.lang.Throwable
      (set s -1:int))
    (finally
      (set s += (call-fn p 1:int))))
  var(s)
```

```hir
;; hir -O1 fn=refT
fn refT (n:int, e:obj) -> int {nothrow unique}
  (def s 0:int)
  (try
    (block
      (if (<:bool var(n) 0:int) (throw (jnew BabbleException "e")))
      (for-range i ..< 0:int var(n)
        (block
          (set s +=
            (match var(e)
              (case (babble-enum E.A#0) var(i))
              (else 1:int))))))
    (catch _:java|java.lang.Throwable
      (set s -1:int))
    (finally
      (set s += (call-fn p 1:int))))
  var(s)
```

```hir
;; hir -O2 fn=refT
fn refT (n:int, e:obj) -> int {nothrow unique}
  (def s 0:int)
  (try
    (block
      (if (<:bool var(n) 0:int) (throw (jnew BabbleException "e")))
      (for-range i ..< 0:int var(n)
        (block
          (set s +=
            (match var(e)
              (case (babble-enum E.A#0) var(i))
              (else 1:int))))))
    (catch _:java|java.lang.Throwable
      (set s -1:int))
    (finally
      (set s += (call-fn p 1:int))))
  var(s)
```

## Effect Refine: Top-Level Namespace Try and Specific Java Catch

```babble
# skip babblebabble: uses Java classes
# skip verifier-lean: outside the fragment: typed catch
# skip wasm: uses java.lang.IllegalStateException
var x = 0
try (def k = 1; x += k; if x < 0 then (throw exception("a"))) catch _: java.lang.IllegalStateException (x = -1) finally ()
def g = fn (n: int): int -> (try (if n < 0 then (throw exception("b")); n) catch (0))
assert(x == 1 and g(-1) == 0 and g(2) == 2)
```

```hir
;; hir -O0 fn=g
fn g (n:int) -> int {nothrow unique}
  (try
    (block
      (if (<:bool var(n) 0:int) (block (throw (jnew BabbleException "b"))))
      var(n))
    (catch _
      0:int))
```

```hir
;; hir -O1 fn=g
fn g (n:int) -> int {nothrow unique}
  (try
    (block
      (if (<:bool var(n) 0:int) (throw (jnew BabbleException "b")))
      var(n))
    (catch _
      0:int))
```

```hir
;; hir -O2 fn=g
fn g (n:int) -> int {nothrow unique}
  (try
    (block
      (if (<:bool var(n) 0:int) (throw (jnew BabbleException "b")))
      var(n))
    (catch _
      0:int))
```

## LICM Java Final Instance Field and Non-Const VarArgsCtor in Loop

```babble
# skip babblebabble: uses Babble's own Java classes
# skip interpreter-lean: unsupported: float, tensor, try/catch, and module imports
# skip wasm: uses JavaClassDemo interop
def Demo = import("org.babblelang.tests").JavaClassDemo
def runJavaF = fn io (n: int): int -> (
    def d = Demo(); var s = 0
    for _ in 0..<n do (
        def f = d.label; def v = Demo.VarArgsCtor(if n > 0 then ("p") else ("q"), 1).summary
        if f != null and v != null then (s += f.length() + v.length())
    )
    if n < 0 then (recurse(0)) else (s)
)
assert(runJavaF(2) == 14)
```

```hir
;; hir -O0 fn=runJavaF
fn runJavaF (n:int) -> int {io}
  (def d (jnew JavaClassDemo))
  (def s 0:int)
  (for-range _ ..< 0:int var(n)
    (block
      (def f (get-jfield JavaClassDemo.label var(d)))
      (def v (get-jfield VarArgsCtor.summary (jnew VarArgsCtor (if (>:bool var(n) 0:int) (block "p") (block "q")) 1:int)))
      (if (and (!=:bool var(f) null) (!=:bool var(v) null)) (box (block (set s += (+:int (jcall String.length (narrow.nonnull var(f))) (jcall String.length (narrow.nonnull var(v))))))))))
  (if (<:bool var(n) 0:int) (block (tail-call runJavaF 0:int)) (block var(s)))
```

```hir
;; hir -O1 fn=runJavaF
fn runJavaF (n:int) -> int {io}
  (def d (jnew JavaClassDemo))
  (def s 0:int)
  (block
    (def $licm0 (get-jfield JavaClassDemo.label var(d)))
    (for-range _ ..< 0:int var(n)
      (block
        (def f var($licm0))
        (def v (get-jfield VarArgsCtor.summary (jnew VarArgsCtor (if (>:bool var(n) 0:int) "p" "q") 1:int)))
        (if (and (!=:bool var(f) null) (!=:bool var(v) null)) (box (set s += (+:int (jcall String.length (narrow.nonnull var(f))) (jcall String.length (narrow.nonnull var(v))))))))))
  (if (<:bool var(n) 0:int) (tail-call runJavaF 0:int) var(s))
```

```hir
;; hir -O2 fn=runJavaF
fn runJavaF (n:int) -> int {io}
  (block
    (def $cse0 name(Demo))
    (def d (jnew JavaClassDemo))
    (def s 0:int)
    (block
      (def $licm0 (get-jfield JavaClassDemo.label var(d)))
      (for-range _ ..< 0:int var(n)
        (block
          (def f var($licm0))
          (def v (get-jfield VarArgsCtor.summary (jnew VarArgsCtor (if (>:bool var(n) 0:int) "p" "q") 1:int)))
          (if (and (!=:bool var($licm0) null) (!=:bool var(v) null)) (box (set s += (+:int (jcall String.length (narrow.nonnull var(f))) (jcall String.length (narrow.nonnull var(v)))))))))))
  (if (<:bool var(n) 0:int) (tail-call runJavaF 0:int) var(s))
```

## LICM Non-Invariant Tensor Index

```babble
# skip babblebabble: has no tensor runtime
# skip interpreter-lean: unsupported: float, tensor, try/catch, and module imports
def runBadTen = fn (t: tensor of (float, 2), n: int): float -> (
    var s = 0.0f
    for i in 0..<n do (s += t.get(i % 2))
    if n < 0 then (recurse(t, 0)) else (s)
)
assert(runBadTen((tensor of (float, 2)).full(1.5f), 2) == 3.0f)
```

```hir
;; hir -O0 fn=runBadTen
fn runBadTen (t:obj, n:int) -> float {pure unique}
  (def s 0.0:float)
  (for-range i ..< 0:int var(n)
    (block
      (set s += (tensor-op OP_GET var(t) (%:int var(i) 2:int)))))
  (if (<:bool var(n) 0:int) (block (tail-call runBadTen var(t) 0:int)) (block var(s)))
```

```hir
;; hir -O1 fn=runBadTen
fn runBadTen (t:obj, n:int) -> float {pure unique}
  (def s 0.0:float)
  (block
    (def $licm0 (tensor-op OP_HOIST_CONTIG_FLOAT var(t)))
    (for-range i ..< 0:int var(n)
      (block
        (set s += (tensor-op OP_GET_HOISTED_FLOAT var($licm0) var(t) (%:int var(i) 2:int) 2:int)))))
  (if (<:bool var(n) 0:int) (tail-call runBadTen var(t) 0:int) var(s))
```

```hir
;; hir -O2 fn=runBadTen
fn runBadTen (t:obj, n:int) -> float {pure unique}
  (def s 0.0:float)
  (block
    (def $licm0 (tensor-op OP_HOIST_CONTIG_FLOAT var(t)))
    (for-range i ..< 0:int var(n)
      (block
        (set s += (tensor-op OP_GET_HOISTED_FLOAT var($licm0) var(t) (%:int var(i) 2:int) 2:int)))))
  (if (<:bool var(n) 0:int) (tail-call runBadTen var(t) 0:int) var(s))
```
