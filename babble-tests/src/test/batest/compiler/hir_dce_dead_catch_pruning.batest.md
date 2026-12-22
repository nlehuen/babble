# HIR DCE: Dead-Catch and Pure Try/Finally Elimination

References: BIP014-I2, org.babblelang.opt.hir.InlinePass, org.babblelang.opt.hir.HirDcePass

```babble
# babble module=dce_mod.ba
export def val = 10
```

```babble
# babble preamble
def addMul = fn (a: int, b: int): int -> (
    def s = a + b
    def d = a - b
    s * d
)
def fib = fn (n: int): int -> (if n < 2 then (n) else (recurse(n - 1) + recurse(n - 2)))
def pick = fn (x: int): int -> (if x > 0 then (addMul(x, 1)) else (0))
```

## HirLicmPass & HirPurity.isDeterministic: loop-invariant ArrayOp.SIZE, As, TypeApply, Logic, and If

```babble
# skip interpreter-lean: unsupported: 'double'
def idT of T = fn (x: T): T -> (x)
def run = fn (arr: array of int, flag: bool, n: int): double -> (
  var i = 0; var acc = 0.0
  while i < n do (
    def k = double(arr.size()) + (if flag and true then (idT of double(1.0)) else (0.0)) + (1 as double)
    acc += k; i += 1
  )
  acc
)
assert(run((array of int).of(10, 20), true, 3) == 12.0)
```

```hir
;; hir -O0 fn=run
fn run (arr:obj, flag:bool, n:int) -> double {pure unique}
  (def i 0:int)
  (def acc 0.0:double)
  (while (<:bool var(i) var(n))
    (block
      (def k (+:double (+:double (proven-convert[double] (array-op SIZE var(arr))) (if (and var(flag) true:bool) (block (call (type-apply name(idT)) 1.0:double)) (block 0.0:double))) (as 1:int double|double|)))
      (set acc += var(k))
      (set i += 1:int)))
  var(acc)
```

```hir
;; hir -O1 fn=run
fn run (arr:obj, flag:bool, n:int) -> double {pure unique}
  (def i 0:int)
  (def acc 0.0:double)
  (while (<:bool var(i) var(n))
    (block
      (def k (+:double (+:double (proven-convert[double] (array-op SIZE var(arr))) (if (and var(flag) true:bool) (call (type-apply name(idT)) 1.0:double) 0.0:double)) (as 1:int double|double|)))
      (set acc += var(k))
      (set i += 1:int)))
  var(acc)
```

```hir
;; hir -O2 fn=run
fn run (arr:obj, flag:bool, n:int) -> double {pure unique}
  (def i 0:int)
  (def acc 0.0:double)
  (while (<:bool var(i) var(n))
    (block
      (def k (+:double (+:double (proven-convert[double] (array-op SIZE var(arr))) (if var(flag) (call (type-apply name(idT)) 1.0:double) 0.0:double)) (as 1:int double|double|)))
      (set acc += var(k))
      (set i += 1:int)))
  var(acc)
```

## Canonical HIR golden: dead-catch elimination on pure nothrow try body

```babble
# skip babblebabble: expects front-end warnings
# skip verifier-lean: outside the fragment: typed catch
def safeAdd = fn (x: int): int -> (
    try (x + 1) catch: exception (0)
)
assert(safeAdd(41) == 42)
```

```diagnostic
warning[W0005]: try block cannot throw; catch clause is unreachable
  --> <input>:9:17
   |
 9 |     try (x + 1) catch: exception (0)
   |                 ^^^^^^^^^^^^^^^^^^^^
```

```hir
;; hir -O0 fn=safeAdd
fn safeAdd (x:int) -> int {nothrow unique}
  (try
    (block
      (+:int var(x) 1:int))
    (catch _:java|org.babblelang.runtime.jvm.BabbleException
      0:int))
```

```hir
;; hir -O1 fn=safeAdd
fn safeAdd (x:int) -> int {nothrow unique}
  (+:int var(x) 1:int)
```

```hir
;; hir -O2 fn=safeAdd
fn safeAdd (x:int) -> int {nothrow unique}
  (+:int var(x) 1:int)
```

## HirDcePass: pure try with dead catch and non-empty finally strips catch only

```babble
# skip babblebabble: expects front-end warnings
# skip interpreter-lean: stuck: No such name: java
# skip wasm: not portable: java.lang.StringBuilder
def log = java.lang.StringBuilder()
def keepFinally = fn io (x: int): int -> (
    try (x + 1) catch: exception (0) finally (log.append("F"))
)
assert(keepFinally(41) == 42 and log.toString() == "F")
```

```diagnostic
warning[W0005]: try block cannot throw; catch clause is unreachable
  --> <input>:10:17
   |
10 |     try (x + 1) catch: exception (0) finally (log.append("F"))
   |                 ^^^^^^^^^^^^^^^^^^^^
```

```hir
;; hir -O0 fn=keepFinally
fn keepFinally (x:int) -> int {io}
  (try
    (block
      (+:int var(x) 1:int))
    (catch _:java|org.babblelang.runtime.jvm.BabbleException
      0:int)
    (finally
      (jcall StringBuilder.append name(log) "F")))
```

```hir
;; hir -O1 fn=keepFinally
fn keepFinally (x:int) -> int {io}
  (try
    (block
      (+:int var(x) 1:int))
    (finally
      (jcall StringBuilder.append name(log) "F")))
```

```hir
;; hir -O2 fn=keepFinally
fn keepFinally (x:int) -> int {io}
  (try
    (block
      (+:int var(x) 1:int))
    (finally
      (jcall StringBuilder.append name(log) "F")))
```

## HirDcePass: top-level namespace try with dead catch

```babble
# skip babblebabble: expects front-end warnings
# skip verifier-lean: outside the fragment: typed catch
def topTry = try (def t = 20; t + 22) catch: exception (0)
assert(topTry == 42)
```

```diagnostic
warning[W0005]: try block cannot throw; catch clause is unreachable
  --> <input>:8:39
   |
 8 | def topTry = try (def t = 20; t + 22) catch: exception (0)
   |                                       ^^^^^^^^^^^^^^^^^^^^
```

```hir
;; hir -O0 top-level
top-level:
  (def addMul (fn-ref addMul))
  (def fib (fn-ref fib))
  (def pick (fn-ref pick))
  (block
    (def $try0
      (try
        (block
          (def t 20:int)
          (+:int var(t) 22:int))
        (catch _:java|org.babblelang.runtime.jvm.BabbleException
          0:int)))
    (def topTry var($try0)))
  (call name(assert) (==:bool name(topTry) 42:int))
```

```hir
;; hir -O1 top-level
top-level:
  (def addMul (fn-ref addMul))
  (def fib (fn-ref fib))
  (def pick (fn-ref pick))
  (def topTry 42:int)
  (call name(assert) true:bool)
```

```hir
;; hir -O2 top-level
top-level:
  (def addMul (fn-ref addMul))
  (def fib (fn-ref fib))
  (def pick (fn-ref pick))
  (def topTry 42:int)
  (call name(assert) true:bool)
```

## HirDcePass: two catches with DCE and finally-only DCE

```babble
# skip babblebabble: expects front-end warnings
# skip interpreter-lean: stuck: No such name: java
# skip wasm: not portable: java.lang.StringBuilder
def log = java.lang.StringBuilder()
def twoCatches = fn io (s: string): int -> (
    try (java.lang.Integer.parseInt(s))
    catch: java.lang.NumberFormatException (def d1 = 1 + 2; -1)
    catch: exception (def d2 = 3 + 4; -2)
    finally (def df = 5 + 6; log.append("X"))
)
assert(twoCatches("bad") == -1 and log.toString() == "X")
```

```diagnostic
warning[W0016]: Unused local variable 'd1'
  --> <input>:11:45
   |
11 |     catch: java.lang.NumberFormatException (def d1 = 1 + 2; -1)
   |                                             ^^^^^^^^^^^^^^ local variable is never read
   |
   = help: remove the unused declaration or bind to '_' / '_d1'

warning[W0016]: Unused local variable 'd2'
  --> <input>:12:23
   |
12 |     catch: exception (def d2 = 3 + 4; -2)
   |                       ^^^^^^^^^^^^^^ local variable is never read
   |
   = help: remove the unused declaration or bind to '_' / '_d2'

warning[W0016]: Unused local variable 'df'
  --> <input>:13:14
   |
13 |     finally (def df = 5 + 6; log.append("X"))
   |              ^^^^^^^^^^^^^^ local variable is never read
   |
   = help: remove the unused declaration or bind to '_' / '_df'
```

```hir
;; hir -O0 fn=twoCatches
fn twoCatches (s:obj) -> int {io}
  (try
    (block
      (jcall Integer.parseInt var(s)))
    (catch _:java|java.lang.NumberFormatException
      (def d1 (+:int 1:int 2:int))
      -1:int)
    (catch _:java|org.babblelang.runtime.jvm.BabbleException
      (def d2 (+:int 3:int 4:int))
      -2:int)
    (finally
      (def df (+:int 5:int 6:int))
      (jcall StringBuilder.append name(log) "X")))
```

```hir
;; hir -O1 fn=twoCatches
fn twoCatches (s:obj) -> int {io}
  (try
    (block
      (jcall Integer.parseInt var(s)))
    (catch _:java|java.lang.NumberFormatException
      -1:int)
    (catch _:java|org.babblelang.runtime.jvm.BabbleException
      -2:int)
    (finally
      (jcall StringBuilder.append name(log) "X")))
```

```hir
;; hir -O2 fn=twoCatches
fn twoCatches (s:obj) -> int {io}
  (try
    (block
      (jcall Integer.parseInt var(s)))
    (catch _:java|java.lang.NumberFormatException
      -1:int)
    (catch _:java|org.babblelang.runtime.jvm.BabbleException
      -2:int)
    (finally
      (jcall StringBuilder.append name(log) "X")))
```
