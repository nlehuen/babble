# `literally (...)`: the `-O1`/`-O2` optimization barrier

References: `BIP048-D4`–`D9` ([bip048](../../../../../docs/design/04-implemented/bip048_literally-optimization-guard.md)), `org.babblelang.ir.hir.HirExpr.Literally`, `org.babblelang.opt.HirLiterally`. Inside `literally (...)`, `-O1` and `-O2` leave the `-O0` HIR as is; outside, it is an opaque value that is never folded, CSE'd, hoisted or dropped; it costs nothing at run time. Its language-level behaviour is in `control/literally.batest.md`.

## Nothing is folded inside, and its value is opaque outside

```babble
def f = fn (): int -> (
    def x = literally (3 + 4)
    x + 1
)
assert(f() == 8)
```

```hir
;; hir -O0,-O1,-O2 fn=f
fn f () -> int {nothrow unique}
  (def x (literally (block (+:int 3:int 4:int))))
  (+:int var(x) 1:int)
```

## Without literally the same function folds to a constant

```babble
def f = fn (): int -> (
    def x = 3 + 4
    x + 1
)
assert(f() == 8)
```

```hir
;; hir -O0 fn=f
fn f () -> int {nothrow unique}
  (def x (+:int 3:int 4:int))
  (+:int var(x) 1:int)
```

```hir
;; hir -O1,-O2 fn=f
fn f () -> int {nothrow unique}
  8:int
```

## An unused literally is never dropped

```babble
# skip babblebabble: reports a different diagnostic
def f = fn (n: int): int -> (
    def unused = literally (n * n)
    n
)
assert(f(3) == 3)
```

```diagnostic
warning[W0016]: Unused local variable 'unused'
  --> <input>:2:5
   |
 2 |     def unused = literally (n * n)
   |     ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^ local variable is never read
   |
   = help: remove the unused declaration or bind to '_' / '_unused'
```

```hir
;; hir -O0 fn=f
fn f (n:int) -> int {nothrow unique}
  (def unused (literally (block (*:int var(n) var(n)))))
  var(n)
```

```hir
;; hir -O1,-O2 fn=f
fn f (n:int) -> int {nothrow unique}
  (literally (block (*:int var(n) var(n))))
  var(n)
```

## Two identical literally are both evaluated: no CSE

```babble
def f = fn (n: int): int -> (literally (n * n) + literally (n * n))
assert(f(3) == 18)
```

```hir
;; hir -O0,-O1,-O2 fn=f
fn f (n:int) -> int {nothrow unique}
  (+:int (literally (block (*:int var(n) var(n)))) (literally (block (*:int var(n) var(n)))))
```

## A literally in a loop is never hoisted out of it

```babble
def f = fn (n: int): int -> (
    var t = 0
    var i = 0
    while i < 3 do (t += literally (n * n); i += 1)
    t
)
assert(f(2) == 12)
```

```hir
;; hir -O0,-O1,-O2 fn=f
fn f (n:int) -> int {nothrow unique}
  (def t 0:int)
  (def i 0:int)
  (while (<:bool var(i) 3:int)
    (block
      (set t += (literally (block (*:int var(n) var(n)))))
      (set i += 1:int)))
  var(t)
```

## Outer constants stay out of literally and stay alive

```babble
def f = fn (): int -> (
    def a = 3
    literally (a + 4)
)
assert(f() == 7)
```

```hir
;; hir -O0,-O1,-O2 fn=f
fn f () -> int {nothrow unique}
  (def a 3:int)
  (literally (block (+:int var(a) 4:int)))
```

## An outer variable assigned inside literally is unknown after it

```babble
def f = fn (): int -> (
    var a = 1
    literally (a = a + 1)
    a + 1
)
assert(f() == 3)
```

```hir
;; hir -O0,-O1,-O2 fn=f
fn f () -> int {nothrow unique}
  (def a 1:int)
  (literally (block (set a (+:int var(a) 1:int))))
  (+:int var(a) 1:int)
```

## Bounds do not flow out of literally: the branch is not pruned

```babble
def f = fn (): int -> (
    def x = literally (5)
    if x > 3 then (1) else (2)
)
assert(f() == 1)
```

```hir
;; hir -O0 fn=f
fn f () -> int {nothrow unique}
  (def x (literally (block 5:int)))
  (if (>:bool var(x) 3:int) (block 1:int) (block 2:int))
```

```hir
;; hir -O1,-O2 fn=f
fn f () -> int {nothrow unique}
  (def x (literally (block 5:int)))
  (if (>:bool var(x) 3:int) 1:int 2:int)
```

## Calls inside literally are not inlined

```babble
def g = fn (k: int): int -> (k + 1)
def f = fn (): int -> (literally (g(2)) + g(2))
assert(f() == 6)
```

```hir
;; hir -O0 fn=f
fn f () -> int {nothrow unique}
  (+:int (literally (block (call-fn g 2:int))) (call-fn g 2:int))
```

```hir
;; hir -O1,-O2 fn=f
fn f () -> int {nothrow unique}
  (+:int (literally (block (call-fn g 2:int))) 3:int)
```

## A function holding literally is inlined, its argument bound to a fresh local

```babble
def h = fn (a: int): int -> (literally (a + 1))
def f = fn (): int -> (h(3))
assert(f() == 4)
```

```hir
;; hir -O0 fn=f
fn f () -> int {nothrow unique}
  (call-fn h 3:int)
```

```hir
;; hir -O1,-O2 fn=f
fn f () -> int {nothrow unique}
  (block
    (def a 3:int)
    (literally (block (+:int var(a) 1:int))))
```

## A record read inside literally is not scalar-replaced

```babble
def P = record (x: int, y: int)
def f = fn (n: int): int -> (
    def p = P(n, n + 1)
    literally (p.x) + p.y
)
assert(f(1) == 3)
```

```hir
;; hir -O0,-O1,-O2 fn=f
fn f (n:int) -> int {nothrow unique}
  (def p (record-new P var(n) (+:int var(n) 1:int)))
  (+:int (literally (block (get-field var(p).x))) (get-field var(p).y))
```

## Inlining a function holding literally keeps its literally

```babble
# skip babblebabble: reports a different diagnostic
def g = fn (n: int): int -> (literally (n * 2); n)
def f = fn (n: int): int -> (
    def r = g(n)
    n
)
assert(f(4) == 4)
```

```diagnostic
warning[W0016]: Unused local variable 'r'
  --> <input>:3:5
   |
 3 |     def r = g(n)
   |     ^^^^^^^^^^^^ local variable is never read
   |
   = help: remove the unused declaration or bind to '_' / '_r'
```

```hir
;; hir -O0 fn=f
fn f (n:int) -> int {nothrow idempotent monotone injective unique}
  (def r (call-fn g var(n)))
  var(n)
```

```hir
;; hir -O1 fn=f
fn f (n:int) -> int {nothrow idempotent monotone injective unique}
  (block
    (def n#2 var(n#1))
    (literally (block (*:int var(n#2) 2:int)))
    var(n#2))
  var(n#1)
```

```hir
;; hir -O2 fn=f
fn f (n:int) -> int {nothrow idempotent monotone injective unique}
  (block
    (def n#2 var(n#1))
    (literally (block (*:int var(n#2) 2:int)))
    var(n#1))
  var(n#1)
```

## literally does not make its function impure: an unused call to it is dropped

At `-O1` the early return keeps `g` from being inlined, and its unused pure call is dropped (`BIP048-D4`); `-O2` inlines it, keeping its `literally` (`BIP048-D7`).

```babble
# skip babblebabble: reports a different diagnostic
def g = fn (n: int): int -> (literally (n * 2); return n; n)
def f = fn (n: int): int -> (
    def r = g(n)
    n
)
assert(f(4) == 4)
```

```diagnostic
warning[W0015]: Unreachable statement after diverging control flow
  --> <input>:1:59
   |
 1 | def g = fn (n: int): int -> (literally (n * 2); return n; n)
   |                                                           ^ never executed

warning[W0016]: Unused local variable 'r'
  --> <input>:3:5
   |
 3 |     def r = g(n)
   |     ^^^^^^^^^^^^ local variable is never read
   |
   = help: remove the unused declaration or bind to '_' / '_r'
```

```hir
;; hir -O0 fn=f
fn f (n:int) -> int {nothrow idempotent monotone injective unique}
  (def r (call-fn g var(n)))
  var(n)
```

```hir
;; hir -O1 fn=f
fn f (n:int) -> int {nothrow idempotent monotone injective unique}
  var(n)
```

```hir
;; hir -O2 fn=f
fn f (n:int) -> int {nothrow idempotent monotone injective unique}
  (block
    (def n#2 var(n#1))
    (literally (block (*:int var(n#2) 2:int)))
    var(n#1))
  var(n#1)
```
