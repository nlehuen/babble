# HIR DCE: Dead Pure Bindings, Unreachable Code, and Discard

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

## HirDcePass: dead pure bindings, discard(...), and unreachable code after return

```babble
# skip babblebabble: expects front-end warnings
# skip interpreter-lean: stuck: No such name: java
# skip wasm: not portable: java.lang.StringBuilder
def log = java.lang.StringBuilder()
def step = fn io (t: string): int -> (log.append(t); 1)
def run = fn io (): int -> (
    def deadPure = addMul(9, 4)
    discard(deadPure + fib(4))
    step("A")
    return pick(3)
    step("Z")
)
assert(run() == 8 and log.toString() == "A")
```

```diagnostic
warning[W0015]: Unreachable statement after diverging control flow
  --> <input>:15:5
   |
15 |     step("Z")
   |     ^^^^^^^^^ never executed
```

```hir
;; hir -O0 fn=run
fn run () -> int {io}
  (def deadPure (call-fn addMul 9:int 4:int))
  (call name(discard) (+:int var(deadPure) (call-fn fib 4:int)))
  (call-fn step "A")
  (return (call-fn pick 3:int))
  (call-fn step "Z")
```

```hir
;; hir -O1 fn=run
fn run () -> int {io}
  (call-fn step "A")
  (return 8:int)
```

```hir
;; hir -O2 fn=run
fn run () -> int {io}
  (call-fn step "A")
  (return 8:int)
```

## HirDcePass: unreachable code after continue and break in a for loop

```babble
# skip babblebabble: expects front-end warnings
# skip interpreter-lean: unsupported: 'list'
# skip wasm: not portable: java.lang.StringBuilder
def log = java.lang.StringBuilder()
def step = fn io (t: string): int -> (log.append(t); 1)
def run = fn io (xs: list of int): int -> (
    var total = 0
    for x in xs do (
        if x < 0 then (continue; step("C"))
        if x > 10 then (break; step("B"))
        total += x
    )
    total
)
assert(run(list(-1, 2, 5, 20, 99)) == 7 and log.toString() == "")
```

```diagnostic
warning[W0015]: Unreachable statement after diverging control flow
  --> <input>:13:34
   |
13 |         if x < 0 then (continue; step("C"))
   |                                  ^^^^^^^^^ never executed

warning[W0015]: Unreachable statement after diverging control flow
  --> <input>:14:32
   |
14 |         if x > 10 then (break; step("B"))
   |                                ^^^^^^^^^ never executed
```

```hir
;; hir -O0 fn=run
fn run (xs:obj) -> int {io}
  (def total 0:int)
  (for x in var(xs)
    (block
      (if (<:bool var(x) 0:int) (box (block
            (continue)
            (call-fn step "C"))))
      (if (>:bool var(x) 10:int) (box (block
            (break)
            (call-fn step "B"))))
      (set total += var(x))))
  var(total)
```

```hir
;; hir -O1 fn=run
fn run (xs:obj) -> int {io}
  (def total 0:int)
  (for x in var(xs)
    (block
      (if (<:bool var(x) 0:int) (box (block (continue))))
      (if (>:bool var(x) 10:int) (box (block (break))))
      (set total += var(x))))
  var(total)
```

```hir
;; hir -O2 fn=run
fn run (xs:obj) -> int {io}
  (def total 0:int)
  (for x in var(xs)
    (block
      (if (<:bool var(x) 0:int) (box (continue)))
      (if (>:bool var(x) 10:int) (box (break)))
      (set total += var(x))))
  var(total)
```

## HirDcePass & HirPurity: dead CoreCollectionRef, FunctionRef, TypeApply, As, and recursive-by-name bindings

```babble
# skip babblebabble: expects front-end warnings
# skip interpreter-lean: unsupported: 'list'
def idG of T = fn (x: T): T -> (x)
def sRec = fn (n: int): int -> (if n <= 0 then (0) else (sRec(n - 1) + 1))
def run = fn (x: int): int -> (
  def d1 = list; def d2 = fn (k: int): int -> (k + 1)
  def d3 = idG of int; def d4 = x as double; def d5 = sRec(2)
  x + 1
)
assert(run(4) == 5)
```

```diagnostic
warning[W0016]: Unused local variable 'd1'
  --> <input>:11:3
   |
11 |   def d1 = list; def d2 = fn (k: int): int -> (k + 1)
   |   ^^^^^^^^^^^^^ local variable is never read
   |
   = help: remove the unused declaration or bind to '_' / '_d1'

warning[W0019]: Unused function 'd2'
  --> <input>:11:18
   |
11 |   def d1 = list; def d2 = fn (k: int): int -> (k + 1)
   |                  ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^ function is never called or referenced
   |
   = help: remove the unused function or prefix its name with '_'

warning[W0016]: Unused local variable 'd3'
  --> <input>:12:3
   |
12 |   def d3 = idG of int; def d4 = x as double; def d5 = sRec(2)
   |   ^^^^^^^^^^^^^^^^^^^ local variable is never read
   |
   = help: remove the unused declaration or bind to '_' / '_d3'

warning[W0016]: Unused local variable 'd4'
  --> <input>:12:24
   |
12 |   def d3 = idG of int; def d4 = x as double; def d5 = sRec(2)
   |                        ^^^^^^^^^^^^^^^^^^^^ local variable is never read
   |
   = help: remove the unused declaration or bind to '_' / '_d4'

warning[W0016]: Unused local variable 'd5'
  --> <input>:12:46
   |
12 |   def d3 = idG of int; def d4 = x as double; def d5 = sRec(2)
   |                                              ^^^^^^^^^^^^^^^^ local variable is never read
   |
   = help: remove the unused declaration or bind to '_' / '_d5'
```

```hir
;; hir -O0 fn=run
fn run (x:int) -> int {pure unique}
  (def d1 core-col(list))
  (def d2 (fn-ref d2))
  (def d3 (type-apply name(idG)))
  (def d4 (as var(x) double|double|))
  (def d5 (call-fn sRec 2:int))
  (+:int var(x) 1:int)
```

```hir
;; hir -O1 fn=run
fn run (x:int) -> int {pure unique}
  (as var(x) double|double|)
  (+:int var(x) 1:int)
```

```hir
;; hir -O2 fn=run
fn run (x:int) -> int {pure unique}
  (as var(x) double|double|)
  (+:int var(x) 1:int)
```

## HirDcePass & HirPurity: dead pure-local Block with nested Block + finite-collection for loop

The dead nested `Block` is deleted, but the inlined `sumL` loop stays: iterating a `list` is not `nothrow`, since a stale `subList` view throws `ConcurrentModificationException` (`BIP032` round 13).

```babble
# skip babblebabble: expects front-end warnings
# skip interpreter-lean: unsupported: 'list'
def sumL = fn (xs: list of int): int -> (var s = 0; for e in xs do (s += e); s)
def run = fn (xs: list of int, p: int): int -> (
  def deadSum = sumL(xs)
  def deadBlk = (def a = p + 1; (def b = a + 2; b))
  xs.size()
)
assert(run(list(1, 2, 3), 4) == 3)
```

```diagnostic
warning[W0016]: Unused local variable 'deadSum'
  --> <input>:10:3
   |
10 |   def deadSum = sumL(xs)
   |   ^^^^^^^^^^^^^^^^^^^^^^ local variable is never read
   |
   = help: remove the unused declaration or bind to '_' / '_deadSum'

warning[W0016]: Unused local variable 'deadBlk'
  --> <input>:11:3
   |
11 |   def deadBlk = (def a = p + 1; (def b = a + 2; b))
   |   ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^ local variable is never read
   |
   = help: remove the unused declaration or bind to '_' / '_deadBlk'
```

```hir
;; hir -O0 fn=run
fn run (xs:obj, p:int) -> int {pure unique}
  (def deadSum (call-fn sumL var(xs)))
  (def deadBlk
    (block
      (def a (+:int var(p) 1:int))
      (block
        (def b (+:int var(a) 2:int))
        var(b))))
  (jcall List.size var(xs))
```

```hir
;; hir -O1 fn=run
fn run (xs:obj, p:int) -> int {pure unique}
  (block
    (def s 0:int)
    (for e in var(xs)
      (block
        (set s += var(e))))
    var(s))
  (jcall List.size var(xs))
```

```hir
;; hir -O2 fn=run
fn run (xs:obj, p:int) -> int {pure unique}
  (block
    (def s 0:int)
    (for e in var(xs)
      (block
        (set s += var(e))))
    var(s))
  (jcall List.size var(xs))
```

## HirPurity: dead mutable-arg call and throwing/non-terminating for loop stay preserved

```babble
# skip babblebabble: expects front-end warnings
# skip interpreter-lean: unsupported: 'list'
def Box = class (var v: int)
def touch = fn (b: mut Box): int -> (b.v += 1; b.v)
def run = fn (b: mut Box, xs: list of int): int -> (
  def d1 = touch(b)
  def d2 = for x in xs do (assert(x > 0); x)
  b.v
)
assert(run(Box(0), list(1, 2)) == 1)
```

```diagnostic
warning[W0016]: Unused local variable 'd1'
  --> <input>:11:3
   |
11 |   def d1 = touch(b)
   |   ^^^^^^^^^^^^^^^^^ local variable is never read
   |
   = help: remove the unused declaration or bind to '_' / '_d1'

warning[W0016]: Unused local variable 'd2'
  --> <input>:12:3
   |
12 |   def d2 = for x in xs do (assert(x > 0); x)
   |   ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^ local variable is never read
   |
   = help: remove the unused declaration or bind to '_' / '_d2'
```

```hir
;; hir -O0 fn=run
fn run (b:obj, xs:obj) -> int {unique}
  (def d1 (call-fn touch var(b)))
  (def d2
    (for x in var(xs)
      (block
        (call name(assert) (>:bool var(x) 0:int))
        var(x))))
  (get-field var(b).v)
```

```hir
;; hir -O1 fn=run
fn run (b:obj, xs:obj) -> int {unique}
  (block
    (set-this-field var(b).v += 1:int)
    (get-field var(b).v))
  (for x in var(xs)
    (block
      (call name(assert) (>:bool var(x) 0:int))
      var(x)))
  (get-field var(b).v)
```

```hir
;; hir -O2 fn=run
fn run (b:obj, xs:obj) -> int {unique}
  (block
    (set-this-field var(b).v += 1:int)
    (get-field var(b).v))
  (for x in var(xs)
    (block
      (call name(assert) (>:bool var(x) 0:int))
      var(x)))
  (get-field var(b).v)
```

## HirDcePass: unused uninitialized def and fn/class param defaults with dead code

```babble
# skip babblebabble: expects front-end warnings
# skip verifier-lean: outside the fragment: default arguments
def fnDef = fn (a: int = (def d = 1; 1 + 2), b: int = (def e = 2; 3 + 4)): int -> (
    def unused: int? = null
    a + b
)
def ClsDef = class (def x: int = (def d = 1; 2 + 3))
assert(fnDef() == 10 and ClsDef().x == 5)
```

```diagnostic
warning[W0016]: Unused local variable 'd'
  --> <input>:8:27
   |
 8 | def fnDef = fn (a: int = (def d = 1; 1 + 2), b: int = (def e = 2; 3 + 4)): int -> (
   |                           ^^^^^^^^^ local variable is never read
   |
   = help: remove the unused declaration or bind to '_' / '_d'

warning[W0016]: Unused local variable 'e'
  --> <input>:8:56
   |
 8 | def fnDef = fn (a: int = (def d = 1; 1 + 2), b: int = (def e = 2; 3 + 4)): int -> (
   |                                                        ^^^^^^^^^ local variable is never read
   |
   = help: remove the unused declaration or bind to '_' / '_e'

warning[W0016]: Unused local variable 'unused'
  --> <input>:9:5
   |
 9 |     def unused: int? = null
   |     ^^^^^^^^^^^^^^^^^^^^^^^ local variable is never read
   |
   = help: remove the unused declaration or bind to '_' / '_unused'

warning[W0016]: Unused local variable 'd'
  --> <input>:12:35
   |
12 | def ClsDef = class (def x: int = (def d = 1; 2 + 3))
   |                                   ^^^^^^^^^ local variable is never read
   |
   = help: remove the unused declaration or bind to '_' / '_d'
```

```hir
;; hir -O0 fn=fnDef
fn fnDef (a:int=(block
    (def d 1:int)
    (+:int 1:int 2:int)), b:int=(block
    (def e 2:int)
    (+:int 3:int 4:int))) -> int {nothrow commutative associative unique}
  (def unused null)
  (+:int var(a) var(b))
```

```hir
;; hir -O1 fn=fnDef
fn fnDef (a:int=3:int, b:int=7:int) -> int {nothrow commutative associative unique}
  (+:int var(a) var(b))
```

```hir
;; hir -O2 fn=fnDef
fn fnDef (a:int=3:int, b:int=7:int) -> int {nothrow commutative associative unique}
  (+:int var(a) var(b))
```

## HirDcePass: unreachable code after throw is eliminated

```babble
# skip babblebabble: expects front-end warnings
# skip interpreter-lean: stuck: No such name: java
# skip wasm: not portable: java.lang.StringBuilder
def log = java.lang.StringBuilder()
def afterThrow = fn io (b: bool): int -> (
    if b then (throw exception("boom"); log.append("DEAD"))
    1
)
assert(afterThrow(false) == 1 and (try (afterThrow(true)) catch: exception (9)) == 9 and log.toString() == "")
```

```diagnostic
warning[W0015]: Unreachable statement after diverging control flow
  --> <input>:10:41
   |
10 |     if b then (throw exception("boom"); log.append("DEAD"))
   |                                         ^^^^^^^^^^^^^^^^^^ never executed
```

```hir
;; hir -O0 fn=afterThrow
fn afterThrow (b:bool) -> int {io}
  (if var(b)
    (block
      (throw (jnew BabbleException "boom"))
      (jcall StringBuilder.append name(log) "DEAD")))
  1:int
```

```hir
;; hir -O1 fn=afterThrow
fn afterThrow (b:bool) -> int {io}
  (if var(b) (throw (jnew BabbleException "boom")))
  1:int
```

```hir
;; hir -O2 fn=afterThrow
fn afterThrow (b:bool) -> int {io}
  (if var(b) (throw (jnew BabbleException "boom")))
  1:int
```

## HirDcePass: named discard argument stays preserved

```babble
# skip interpreter-lean: unsupported: named arguments to discard
def runNamed = fn (x: int): int -> (discard(value: x + 1); x)
assert(runNamed(5) == 5)
```

```hir
;; hir -O0,-O1 fn=runNamed
fn runNamed (x:int) -> int {nothrow unique}
  (call name(discard) value=(+:int var(x) 1:int))
  var(x)
```

```hir
;; hir -O2 fn=runNamed
fn runNamed (x:int) -> int {nothrow unique}
  (call name(discard) value=(+:int var(x) 1:int))
  var(x)
```

## HirDcePass: top-level reassigned discard shadowing via DynamicCall (1-arg)

```babble
var discard = fn (x: int): int -> (x * 2)
discard = fn (x: int): int -> (x * 3)
def run = fn io (x: int): int -> (discard(x))
assert(run(4) == 12)
```

```hir
;; hir -O0,-O1 fn=run
fn run (x:int) -> int {io}
  (call name(discard) var(x))
```

```hir
;; hir -O2 fn=run
fn run (x:int) -> int {io}
  (call name(discard) var(x))
```

## HirDcePass: top-level reassigned discard shadowing via DynamicCall (2-arg)

```babble
var discard = fn (a: int, b: int): int -> (a + b)
discard = fn (a: int, b: int): int -> (a + b + 1)
def run = fn io (x: int): int -> (discard(x, 3))
assert(run(4) == 8)
```

```hir
;; hir -O0,-O1 fn=run
fn run (x:int) -> int {io}
  (call name(discard) var(x) 3:int)
```

```hir
;; hir -O2 fn=run
fn run (x:int) -> int {io}
  (call name(discard) var(x) 3:int)
```

## HirDcePass: cross-module mut nothrow method call on this.field is not eliminated

A `fn mut nothrow` method called on `this.field` mutates receiver state and must not be marked `PURE` by `EffectChecker.recordCallEffectsInExpr` or dropped by `HirDcePass` at `-O1`/`-O2`.

```babble
# skip interpreter-lean: virtual modules
def text = import("std/text")
def Accum = class () (
  private def sb: mut shared text.StringBuilder = text.StringBuilder()

  def flush = fn mut (part: string): string -> (
    this.sb.append(part)
    def out = this.sb.toString()
    this.sb.clear()
    out
  )
)
def a = Accum()
assert(a.flush("hi") == "hi")
assert(a.flush("ok") == "ok")
```

```hir
;; hir -O0 fn=Accum.flush
fn Accum.flush (part:obj) -> obj {mut unique}
  (call-method (get-this-field sb).append var(part))
  (def out (call-method (get-this-field sb).toString))
  (call-method (get-this-field sb).clear)
  var(out)
```

```hir
;; hir -O1 fn=Accum.flush
fn Accum.flush (part:obj) -> obj {mut unique}
  (call-method (get-this-field sb).append var(part))
  (def out
    (block
      (def $this#1 (get-this-field sb))
      (block
        (def buf (get-field var($this#1).buf))
        (def count (get-field var($this#1).len))
        (jcall String.copyValueOf var(buf) 0:int var(count)))))
  (block
    (def $this#2 (get-this-field sb))
    (set-this-field var($this#2).len 0:int)
    null)
  var(out)
```

```hir
;; hir -O2 fn=Accum.flush
fn Accum.flush (part:obj) -> obj {mut unique}
  (block
    (def $cse0 (get-this-field sb))
    (call-method var($cse0).append var(part))
    (def out
      (block
        (def buf (get-field var($cse0).buf))
        (def count (get-field var($cse0).len))
        (jcall String.copyValueOf var(buf) 0:int var(count))))
    (block
      (set-this-field var($cse0).len 0:int)
      null))
  var(out)
```

## HirDcePass: mut nothrow call on this is not CSE'd or dropped

```babble
def Counter = class () (
  private var n: int = 0
  def reset = fn mut nothrow (): null -> (this.n = 0; null)
  def bump = fn mut nothrow (): int -> (this.n += 1; this.n)
  def run = fn mut nothrow (): int -> (
    def s = this.bump() + this.bump()
    this.reset()
    s + this.bump()
  )
)
def c = Counter()
assert(c.run() == 4)
```

```hir
;; hir -O0 fn=Counter.run
fn Counter.run () -> int {mut nothrow unique}
  (def s (+:int (call-method this.bump) (call-method this.bump)))
  (call-method this.reset)
  (+:int var(s) (call-method this.bump))
```

```hir
;; hir -O1 fn=Counter.run
fn Counter.run () -> int {mut nothrow unique}
  (def s (+:int (block
        (set-this-field n += 1:int)
        (get-this-field n)) (block
        (set-this-field n += 1:int)
        (get-this-field n))))
  (block
    (set-this-field n 0:int)
    null)
  (+:int var(s) (block
      (set-this-field n += 1:int)
      (get-this-field n)))
```

```hir
;; hir -O2 fn=Counter.run
fn Counter.run () -> int {mut nothrow unique}
  (def s (+:int (block
        (set-this-field n += 1:int)
        (get-this-field n)) (block
        (set-this-field n += 1:int)
        (get-this-field n))))
  (block
    (set-this-field n 0:int)
    null)
  (+:int var(s) (block
      (set-this-field n += 1:int)
      (get-this-field n)))
```
