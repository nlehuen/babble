# Tuple optimizations: constant folding and direct spread unpacking (`BIP059`)

References: `BIP059` §3–§4 (`HirConstFolder.tryFoldCoreMethodCall`, `HirCallLowerer` zero-allocation direct concrete-tuple spread unpacking, side-effect preservation).

```babble
;; babble preamble
def add2 = fn (a: int, b: int): int -> (a + b)
def add3 = fn (a: int, b: int, c: int): int -> (a + b + c)
```

```skip
interpreter-lean: unsupported: 'tuple'; unsupported: spread arguments
```

## Pure tuple size folds to constant at O1 and O2

```babble
def f = fn (x: int): int -> (tuple(x, "hi", true).size())
assert(f(7) == 3)
```

```hir
;; hir -O0 fn=f
fn f (x:int) -> int {nothrow unique}
  (core-call tuple.size (core-new tuple var(x) "hi" true:bool))
```

```hir
;; hir -O1,-O2 fn=f
fn f (x:int) -> int {nothrow unique}
  3:int
```

## Pure tuple literal get folds to element expression at O1 and O2

```babble
def f = fn (x: int): int -> (tuple(10, "hi", x).get(2))
assert(f(42) == 42)
```

```hir
;; hir -O0 fn=f
fn f (x:int) -> int {nothrow unique}
  (core-call tuple.get (core-new tuple 10:int "hi" var(x)) 2:int)
```

```hir
;; hir -O1,-O2 fn=f
fn f (x:int) -> int {nothrow unique}
  var(x)
```

## Impure tuple element prevents dropping side effect on size and get

```babble
var hits = 0
def bump = fn io (): int -> (hits += 1; hits)
def f = fn io (): int -> (tuple(bump(), 99).get(1) + tuple(bump(), 1).size())
assert(f() == 101 and hits == 2)
```

```hir
;; hir -O0 fn=f
fn f () -> int {io}
  (+:int (core-call tuple.get (core-new tuple (call-fn bump) 99:int) 1:int) (core-call tuple.size (core-new tuple (call-fn bump) 1:int)))
```

```hir
;; hir -O1,-O2 fn=f
fn f () -> int {io}
  (+:int (core-call tuple.get (core-new tuple (call-fn bump) 99:int) 1:int) (core-call tuple.size (core-new tuple (call-fn bump) 1:int)))
```

## Spreading literal tuple into direct call unpacks without tuple allocation

```babble
def f = fn (a: int, b: int): int -> (add2(...tuple(a, b)))
assert(f(3, 4) == 7)
```

```hir
;; hir -O0 fn=f
fn f (a:int, b:int) -> int {nothrow unique}
  (block
    (def $arg0 var(a))
    (def $arg1 var(b))
    (call-fn add2 var($arg0) var($arg1)))
```

```hir
;; hir -O1 fn=f
fn f (a:int, b:int) -> int {nothrow unique}
  (block
    (def $arg0 var(a))
    (def $arg1 var(b))
    (+:int var($arg0) var($arg1)))
```

```hir
;; hir -O2 fn=f
fn f (a:int, b:int) -> int {nothrow unique}
  (+:int var(a) var(b))
```

## Spreading tuple variable into direct call unpacks to indexed gets

```babble
def f = fn (p: tuple of (int, int)): int -> (add3(1, ...p))
assert(f(tuple(2, 3)) == 6)
```

```hir
;; hir -O0 fn=f
fn f (p:obj) -> int {nothrow unique}
  (block
    (def $arg0 1:int)
    (def $tup0 var(p))
    (call-fn add3 var($arg0) (core-call tuple.get var($tup0) 0:int) (core-call tuple.get var($tup0) 1:int)))
```

```hir
;; hir -O1 fn=f
fn f (p:obj) -> int {nothrow unique}
  (block
    (def $tup0 var(p))
    (block
      (def b (core-call tuple.get var($tup0) 0:int))
      (def c (core-call tuple.get var($tup0) 1:int))
      (+:int (+:int var(b) 1:int) var(c))))
```

```hir
;; hir -O2 fn=f
fn f (p:obj) -> int {nothrow unique}
  (block
    (def b (core-call tuple.get var(p) 0:int))
    (def c (core-call tuple.get var(p) 1:int))
    (+:int (+:int var(b) 1:int) var(c)))
```
