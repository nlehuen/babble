# HIR Purity: Try/Catch/Finally, Determinism, and Loops

References: `BIP027-D1`, `BIP027-I6`, `org.babblelang.ir.egraph.{EGraph,ENode,AlgebraicRules}`, `org.babblelang.opt.HirPurity`.

```babble
# babble module=ext_rec.ba
export def ExtRec = record (v: int) (
    def getPure = fn nothrow (): int -> (try (this.v) finally ())
    def getThrow = fn (): int -> (if this.v < 0 then (throw exception("neg")); try (this.v) finally ())
    def getVol = fn volatile nothrow (): int -> (def n = java.lang.System.lineSeparator().length(); try (this.v + n) finally ())
)
```

```babble
# babble preamble
var tick = 0
def bump = fn io (): int -> (tick += 1; tick)
def bigInt = fn nothrow (x: int): int -> (try (x) finally ())
def volLen = fn volatile nothrow (): int -> (def n = java.lang.System.lineSeparator().length(); try (n) finally ())
```

```skip
babblebabble: uses Java classes
wasm: not portable: java.lang.System.lineSeparator
```

## HirPurity.isTryPureNothrowTerminating: pure/impure catch and finally before DCE strips catches

```babble
# skip verifier-lean: outside the fragment: typed catch
def run = fn io (x: int): int -> (
    def a = (try (x + 1) catch: exception (x + 2)) + 0
    def b = (try (x + 1) catch: exception (bump())) + 0
    def c = (try (x + 1) catch: exception (x + 2) finally (def z = x + 3; discard(z))) + 0
    def d = (try (x + 1) finally (discard(bump()))) + 0
    a + b + c + d
)
assert(run(2) == 12 and tick == 1)
```

```diagnostic
warning[W0005]: try block cannot throw; catch clause is unreachable
  --> <input>:6:26
   |
 6 |     def a = (try (x + 1) catch: exception (x + 2)) + 0
   |                          ^^^^^^^^^^^^^^^^^^^^^^^^

warning[W0005]: try block cannot throw; catch clause is unreachable
  --> <input>:7:26
   |
 7 |     def b = (try (x + 1) catch: exception (bump())) + 0
   |                          ^^^^^^^^^^^^^^^^^^^^^^^^^

warning[W0005]: try block cannot throw; catch clause is unreachable
  --> <input>:8:26
   |
 8 |     def c = (try (x + 1) catch: exception (x + 2) finally (def z = x + 3; discard(z))) + 0
   |                          ^^^^^^^^^^^^^^^^^^^^^^^^
```

```hir
;; hir -O0 fn=run
fn run (x:int) -> int {io}
  (def a (+:int (try
        (block
          (+:int var(x) 1:int))
        (catch _:java|org.babblelang.runtime.jvm.BabbleException
          (+:int var(x) 2:int))) 0:int))
  (def b (+:int (try
        (block
          (+:int var(x) 1:int))
        (catch _:java|org.babblelang.runtime.jvm.BabbleException
          (call-fn bump))) 0:int))
  (def c (+:int (try
        (block
          (+:int var(x) 1:int))
        (catch _:java|org.babblelang.runtime.jvm.BabbleException
          (+:int var(x) 2:int))
        (finally
          (def z (+:int var(x) 3:int))
          (call name(discard) var(z)))) 0:int))
  (def d (+:int (try
        (block
          (+:int var(x) 1:int))
        (finally
          (call name(discard) (call-fn bump)))) 0:int))
  (+:int (+:int (+:int var(a) var(b)) var(c)) var(d))
```

```hir
;; hir -O1 fn=run
fn run (x:int) -> int {io}
  (def a (+:int var(x) 1:int))
  (def b (+:int var(x) 1:int))
  (def c
    (try
      (block
        (+:int var(x) 1:int))
      (finally
        null)))
  (def d
    (try
      (block
        (+:int var(x) 1:int))
      (finally
        (call name(discard) (call-fn bump)))))
  (+:int (+:int (+:int var(a) var(b)) var(c)) var(d))
```

```hir
;; hir -O2 fn=run
fn run (x:int) -> int {io}
  (def a (+:int var(x) 1:int))
  (def c
    (try
      (block
        var(a))
      (finally
        null)))
  (def d
    (try
      (block
        var(a))
      (finally
        (call name(discard) (call-fn bump)))))
  (+:int (+:int (+:int var(a) var(a)) var(c)) var(d))
```

## HirPurity: top-level namespace-scoped block, try, catch, and finally

```babble
# skip verifier-lean: outside the fragment: typed catch
discard((def tb = 1; tb))
def r1 = (try (def ta = 1; ta) finally (discard(2))) + 0
def r2 = (try (1) finally (def tf = 2; discard(tf))) + 0
def r3 = (try (1) catch: exception (def tc = 2; tc)) + 0
assert(r1 == 1 and r2 == 1 and r3 == 1)
```

```diagnostic
warning[W0005]: try block cannot throw; catch clause is unreachable
  --> <input>:8:19
   |
 8 | def r3 = (try (1) catch: exception (def tc = 2; tc)) + 0
   |                   ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

```hir
;; hir -O0 top-level
top-level:
  (def tick 0:int)
  (def bump (fn-ref bump))
  (def bigInt (fn-ref bigInt))
  (def volLen (fn-ref volLen))
  (call name(discard) (block
      (def tb 1:int)
      var(tb)))
  (block
    (def $try0 (+:int (try
          (block
            (def ta 1:int)
            var(ta))
          (finally
            (call name(discard) 2:int))) 0:int))
    (def r1 var($try0)))
  (block
    (def $try1 (+:int (try
          (block
            1:int)
          (finally
            (def tf 2:int)
            (call name(discard) var(tf)))) 0:int))
    (def r2 var($try1)))
  (block
    (def $try2 (+:int (try
          (block
            1:int)
          (catch _:java|org.babblelang.runtime.jvm.BabbleException
            (def tc 2:int)
            var(tc))) 0:int))
    (def r3 var($try2)))
  (call name(assert) (and (and (==:bool name(r1) 1:int) (==:bool name(r2) 1:int)) (==:bool name(r3) 1:int)))
```

```hir
;; hir -O1 top-level
top-level:
  (def tick 0:int)
  (def bump (fn-ref bump))
  (def bigInt (fn-ref bigInt))
  (def volLen (fn-ref volLen))
  (block
    (def $try0
      (try
        (block
          1:int)
        (finally
          null)))
    (def r1 var($try0)))
  (block
    (def $try1
      (try
        (block
          1:int)
        (finally
          null)))
    (def r2 var($try1)))
  (def r3 1:int)
  (call name(assert) (and (==:bool name(r1) 1:int) (==:bool name(r2) 1:int)))
```

```hir
;; hir -O2 top-level
top-level:
  (def tick 0:int)
  (def bump (fn-ref bump))
  (def bigInt (fn-ref bigInt))
  (def volLen (fn-ref volLen))
  (block
    (def $try0
      (try
        (block
          1:int)
        (finally
          null)))
    (def r1 var($try0)))
  (block
    (def $try1
      (try
        (block
          1:int)
        (finally
          null)))
    (def r2 var($try1)))
  (def r3 1:int)
  (call name(assert) (and (==:bool name(r1) 1:int) (==:bool name(r2) 1:int)))
```

## HirPurity.isDeterministic: volatile nothrow record and interface methods in while

```babble
# skip interpreter-lean: stuck: No such name: java
def VI = interface (def vt: fn volatile nothrow (): int)
def VR = record (k: int) implements VI (
    def vt = fn volatile nothrow (): int -> (def n = volLen(); try (this.k + n) finally ())
)
def run = fn volatile (n: int, vr: VR, vi: VI): int -> (
    var a = 0; var i = 0
    while i < n do (a += vr.vt() + vi.vt(); i += 1); a
)
assert(run(2, VR(1), VR(1)) >= 8)
```

```hir
;; hir -O0 fn=run
fn run (n:int, vr:obj, vi:obj) -> int {volatile nothrow unique}
  (def a 0:int)
  (def i 0:int)
  (while (<:bool var(i) var(n))
    (block
      (set a += (+:int (call-method var(vr).vt) (call-iface var(vi).vt)))
      (set i += 1:int)))
  var(a)
```

```hir
;; hir -O1 fn=run
fn run (n:int, vr:obj, vi:obj) -> int {volatile nothrow unique}
  (def a 0:int)
  (def i 0:int)
  (block
    (def $licm0 (get-field var(vr).k))
    (def $licm1 (get-field var(vi).k))
    (while (<:bool var(i) var(n#1))
      (block
        (set a += (+:int (block
              (def n#2
                (block
                  (def n#3 (jcall String.length (jcall System.lineSeparator)))
                  var(n#3)))
              (+:int var($licm0) var(n#2))) (block
              (def n#4
                (block
                  (def n#5 (jcall String.length (jcall System.lineSeparator)))
                  var(n#5)))
              (+:int var($licm1) var(n#4)))))
        (set i += 1:int))))
  var(a)
```

```hir
;; hir -O2 fn=run
fn run (n:int, vr:obj, vi:obj) -> int {volatile nothrow unique}
  (def a 0:int)
  (def i 0:int)
  (block
    (def $licm0 (get-field var(vr).k))
    (def $licm1 (get-field var(vi).k))
    (while (<:bool var(i) var(n#1))
      (block
        (set a += (+:int (block
              (def n#2
                (block
                  (def n#3 (jcall String.length (jcall System.lineSeparator)))
                  var(n#3)))
              (+:int var($licm0) var(n#2))) (block
              (def n#4
                (block
                  (def n#5 (jcall String.length (jcall System.lineSeparator)))
                  var(n#5)))
              (+:int var($licm1) var(n#4)))))
        (set i += 1:int))))
  var(a)
```

## HirPurity.isDeterministic: volatile nothrow fn, Java call, and nested volatile child in while

```babble
# skip interpreter-lean: stuck: No such name: java
def run = fn volatile (n: int): int -> (
    var a = 0; var i = 0
    while i < n do (
        a += volLen() + java.lang.System.lineSeparator().length() + bigInt(volLen() + volLen())
        i += 1
    ); a
)
assert(run(2) >= 8)
```

```hir
;; hir -O0 fn=run
fn run (n:int) -> int {volatile nothrow unique}
  (def a 0:int)
  (def i 0:int)
  (while (<:bool var(i) var(n))
    (block
      (set a += (+:int (+:int (call-fn volLen) (jcall String.length (jcall System.lineSeparator))) (call-fn bigInt (+:int (call-fn volLen) (call-fn volLen)))))
      (set i += 1:int)))
  var(a)
```

```hir
;; hir -O1 fn=run
fn run (n:int) -> int {volatile nothrow unique}
  (def a 0:int)
  (def i 0:int)
  (while (<:bool var(i) var(n#1))
    (block
      (set a += (+:int (+:int (block
              (def n#2 (jcall String.length (jcall System.lineSeparator)))
              var(n#2)) (jcall String.length (jcall System.lineSeparator))) (block
            (def x (+:int (block
                  (def n#3 (jcall String.length (jcall System.lineSeparator)))
                  var(n#3)) (block
                  (def n#4 (jcall String.length (jcall System.lineSeparator)))
                  var(n#4))))
            var(x))))
      (set i += 1:int)))
  var(a)
```

```hir
;; hir -O2 fn=run
fn run (n:int) -> int {volatile nothrow unique}
  (def a 0:int)
  (def i 0:int)
  (while (<:bool var(i) var(n#1))
    (block
      (set a += (+:int (+:int (block
              (def n#2 (jcall String.length (jcall System.lineSeparator)))
              var(n#2)) (jcall String.length (jcall System.lineSeparator))) (block
            (def x (+:int (block
                  (def n#3 (jcall String.length (jcall System.lineSeparator)))
                  var(n#3)) (block
                  (def n#4 (jcall String.length (jcall System.lineSeparator)))
                  var(n#4))))
            var(x))))
      (set i += 1:int)))
  var(a)
```

## HirPurity: volatile and impure For loops inside blocks

```babble
# skip interpreter-lean: unsupported: 'array'
def run = fn io (n: int, xs: shared array of int): int -> (
    var a = 0; var i = 0
    while i < n do (
        a += bigInt((for _ in xs do (discard(volLen())); 1))
        def u = (for _ in xs do (discard(bump())); 1)
        a += u; i += 1
    ); a
)
assert(run(2, freeze(array.of(1, 2))) == 4 and tick == 4)
```

```hir
;; hir -O0 fn=run
fn run (n:int, xs:obj) -> int {io}
  (def a 0:int)
  (def i 0:int)
  (while (<:bool var(i) var(n))
    (block
      (set a +=
        (block
          (def $try0
            (block
              (for _#1 in var(xs)
                (block
                  (call name(discard) (call-fn volLen))))
              1:int))
          (call-fn bigInt var($try0))))
      (def u
        (block
          (for _#2 in var(xs)
            (block
              (call name(discard) (call-fn bump))))
          1:int))
      (set a += var(u))
      (set i += 1:int)))
  var(a)
```

```hir
;; hir -O1 fn=run
fn run (n:int, xs:obj) -> int {io}
  (def a 0:int)
  (def i 0:int)
  (while (<:bool var(i) var(n))
    (block
      (set a +=
        (block
          (def x
            (block
              (for _#1 in var(xs)
                (block
                  null))
              1:int))
          var(x)))
      (def u
        (block
          (for _#2 in var(xs)
            (block
              (call name(discard) (call-fn bump))))
          1:int))
      (set a += var(u))
      (set i += 1:int)))
  var(a)
```

```hir
;; hir -O2 fn=run
fn run (n:int, xs:obj) -> int {io}
  (def a 0:int)
  (def i 0:int)
  (while (<:bool var(i) var(n))
    (block
      (set a +=
        (block
          (block
            (for _#1 in var(xs)
              (block
                null))
            1:int)
          1:int))
      (block
        (for _#2 in var(xs)
          (block
            (call name(discard) (call-fn bump))))
        1:int)
      (set a += 1:int)
      (set i += 1:int)))
  var(a)
```
