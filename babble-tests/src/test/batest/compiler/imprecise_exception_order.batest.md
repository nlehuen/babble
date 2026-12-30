# Imprecise exception order: shared swapped operands and fused throwing pipelines

References: BIP096-D4, BIP096-D6, BIP044 §5, org.babblelang.ir.egraph.AeGraph, org.babblelang.opt.hir.HirPipelineLifter

A program that throws from two operands of the same expression may raise either exception. The optimizer
uses that freedom to share `x + y` with `y + x`, and to fuse a loop that fills a list with the loop that
reads it. It never drops an exception.

```babble
# babble preamble
def a = fn (x: int): int -> (
    if x < 0 then (throw exception("A")) else if x == 0 then (1) else (a(x - 1) * 3 % 1001)
)
def b = fn (x: int): int -> (
    if x < 0 then (throw exception("B")) else if x == 0 then (1) else (b(x - 1) * 5 % 1001)
)
```

## Swapped sums of divisions share one value

```babble
def f = fn (x: int, y: int): int -> ((100 // x + 90 % y) * (90 % y + 100 // x))
println(f(3, 4))
println(try (f(0, 4)) catch _ (-1))
println(try (f(3, 0)) catch _ (-1))
```

```hir
;; hir -O0 fn=f
fn f (x:int, y:int) -> int {pure unique}
  (*:int (+:int (//:int 100:int var(x)) (%:int 90:int var(y))) (+:int (%:int 90:int var(y)) (//:int 100:int var(x))))
```

```hir
;; hir -O1 fn=f
fn f (x:int, y:int) -> int {pure unique}
  (*:int (+:int (//:int 100:int var(x)) (%:int 90:int var(y))) (+:int (%:int 90:int var(y)) (//:int 100:int var(x))))
```

```hir
;; hir -O2 fn=f
fn f (x:int, y:int) -> int {pure unique}
  (block
    (def $cse0 (//:int 100:int var(x)))
    (def $cse1 (%:int 90:int var(y)))
    (def $cse2 (+:int var($cse0) var($cse1)))
    (*:int var($cse2) var($cse2)))
```

```stdout
1225
-1
-1
```

## Swapped sums of calls may raise either exception

```babble
def f = fn (x: int, y: int): int -> ((a(x) + b(y)) * (b(y) + a(x)))
println(f(3, 4))
println(f(-1, -1))
```

```hir
;; hir -O0 fn=f
fn f (x:int, y:int) -> int {pure unique}
  (*:int (+:int (call-fn a var(x)) (call-fn b var(y))) (+:int (call-fn b var(y)) (call-fn a var(x))))
```

```hir
;; hir -O1 fn=f
fn f (x:int, y:int) -> int {pure unique}
  (*:int (+:int (call-fn a var(x)) (call-fn b var(y))) (+:int (call-fn b var(y)) (call-fn a var(x))))
```

```hir
;; hir -O2 fn=f
fn f (x:int, y:int) -> int {pure unique}
  (block
    (def $cse0 (call-fn a var(x)))
    (def $cse1 (call-fn b var(y)))
    (def $cse2 (+:int var($cse0) var($cse1)))
    (*:int var($cse2) var($cse2)))
```

```stdout
425104
```

```error-any
A
B
```

## A reordered comparison keeps both exceptions

```babble
def f = fn (x: int, y: int): bool -> ((a(x) + b(y)) == (b(y) + a(x)))
println(f(1, 2))
println(try (f(-1, 2)) catch _ ("caught"))
println(try (f(1, -2)) catch _ ("caught"))
```

```hir
;; hir -O0 fn=f
fn f (x:int, y:int) -> bool {pure unique}
  (==:bool (+:int (call-fn a var(x)) (call-fn b var(y))) (+:int (call-fn b var(y)) (call-fn a var(x))))
```

```hir
;; hir -O1 fn=f
fn f (x:int, y:int) -> bool {pure unique}
  (==:bool (+:int (call-fn a var(x)) (call-fn b var(y))) (+:int (call-fn b var(y)) (call-fn a var(x))))
```

```hir
;; hir -O2 fn=f
fn f (x:int, y:int) -> bool {pure unique}
  (block
    (call-fn a var(x))
    (call-fn b var(y))
    true:bool)
```

```stdout
true
caught
caught
```

## Literally pins the operand order

```babble
def f = fn (x: int, y: int): int -> (literally (a(x) + b(y)) * literally (b(y) + a(x)))
println(f(1, 2))
f(-1, -1)
```

```hir
;; hir -O0 fn=f
fn f (x:int, y:int) -> int {pure unique}
  (*:int (literally (block (+:int (call-fn a var(x)) (call-fn b var(y))))) (literally (block (+:int (call-fn b var(y)) (call-fn a var(x))))))
```

```hir
;; hir -O1 fn=f
fn f (x:int, y:int) -> int {pure unique}
  (*:int (literally (block (+:int (call-fn a var(x)) (call-fn b var(y))))) (literally (block (+:int (call-fn b var(y)) (call-fn a var(x))))))
```

```hir
;; hir -O2 fn=f
fn f (x:int, y:int) -> int {pure unique}
  (*:int (literally (block (+:int (call-fn a var(x)) (call-fn b var(y))))) (literally (block (+:int (call-fn b var(y)) (call-fn a var(x))))))
```

```stdout
784
```

```error
A
```

## A list of quotients fuses with its throwing consumer

```babble
# skip interpreter-lean: unsupported: 'list'
def f = fn (xs: const list of int): int -> (
    def tmp = list of int ()
    for x in xs do (tmp.add(100 // x))
    var s = 0
    for y in tmp do (s += a(50 - y))
    s
)
println(f(list(2, 3, 4)))
println(f(list(1, 0)))
```

```hir
;; hir -O0 fn=f
fn f (xs:obj) -> int {pure unique}
  (def tmp (core-new list))
  (for x in var(xs)
    (block
      (jcall List.add var(tmp) (//:int 100:int var(x)))))
  (def s 0:int)
  (for y in var(tmp)
    (block
      (set s += (call-fn a (-:int 50:int var(y))))))
  var(s)
```

```hir
;; hir -O1 fn=f
fn f (xs:obj) -> int {pure unique}
  (def tmp (core-new list))
  (for x in var(xs)
    (block
      (jcall List.add var(tmp) (//:int 100:int var(x)))))
  (def s 0:int)
  (for y in var(tmp)
    (block
      (set s += (call-fn a (-:int 50:int var(y))))))
  var(s)
```

```hir
;; hir -O2 fn=f
fn f (xs:obj) -> int {pure unique}
  (def s 0:int)
  (for x in var(xs)
    (block
      (def y#0 (//:int 100:int var(x)))
      (set s += (call-fn a (-:int 50:int var(y#0))))))
  var(s)
```

```stdout
429
```

```error-any
A
java.lang.ArithmeticException: / by zero
```

## A throwing filter stays after its map

```babble
# skip interpreter-lean: unsupported: 'list'
def f = fn (n: int, k: int): int -> (
    def tmp = list of int ()
    for x in 0..<n do (tmp.add(100 // (x - k)))
    var s = 0
    for y in tmp do (if 90 % y > 1 then (s += y))
    s
)
println(f(5, 7))
println(try (f(5, 3)) catch _ ("caught"))
```

```hir
;; hir -O0 fn=f
fn f (n:int, k:int) -> int {pure unique}
  (def tmp (core-new list))
  (for-range x ..< 0:int var(n)
    (block
      (jcall List.add var(tmp) (//:int 100:int (-:int var(x) var(k))))))
  (def s 0:int)
  (for y in var(tmp)
    (block
      (if (>:bool (%:int 90:int var(y)) 1:int) (box (block (set s += var(y)))))))
  var(s)
```

```hir
;; hir -O1 fn=f
fn f (n:int, k:int) -> int {pure unique}
  (def tmp (core-new list))
  (for-range x ..< 0:int var(n)
    (block
      (jcall List.add var(tmp) (//:int 100:int (-:int var(x) var(k))))))
  (def s 0:int)
  (for y in var(tmp)
    (block
      (if (>:bool (%:int 90:int var(y)) 1:int) (box (set s += var(y))))))
  var(s)
```

```hir
;; hir -O2 fn=f
fn f (n:int, k:int) -> int {pure unique}
  (def s 0:int)
  (for-range x ..< 0:int var(n)
    (block
      (def y#0 (//:int 100:int (-:int var(x) var(k))))
      (if (>:bool (%:int 90:int var(y#0)) 1:int) (box (set s += var(y#0))))))
  var(s)
```

```stdout
0
caught
```

## An early return keeps the producer loop whole

```babble
# skip interpreter-lean: unsupported: 'list'
def f = fn (n: int, k: int): int -> (
    def tmp = list of int ()
    for x in 0..<n do (tmp.add(100 // (x - k)))
    for y in tmp do (if y != 0 then (return y))
    0
)
println(f(5, -1))
println(try (f(5, 3)) catch _ ("caught"))
```

```hir
;; hir -O0 fn=f
fn f (n:int, k:int) -> int {pure unique}
  (def tmp (core-new list))
  (for-range x ..< 0:int var(n)
    (block
      (jcall List.add var(tmp) (//:int 100:int (-:int var(x) var(k))))))
  (for y in var(tmp)
    (block
      (if (!=:bool var(y) 0:int) (block (return var(y))))))
  0:int
```

```hir
;; hir -O1 fn=f
fn f (n:int, k:int) -> int {pure unique}
  (def tmp (core-new list))
  (for-range x ..< 0:int var(n)
    (block
      (jcall List.add var(tmp) (//:int 100:int (-:int var(x) var(k))))))
  (for y in var(tmp)
    (block
      (if (!=:bool var(y) 0:int) (return var(y)))))
  0:int
```

```hir
;; hir -O2 fn=f
fn f (n:int, k:int) -> int {pure unique}
  (def tmp (core-new list))
  (for-range x ..< 0:int var(n)
    (block
      (jcall List.add var(tmp) (//:int 100:int (-:int var(x) var(k))))))
  (for y in var(tmp)
    (block
      (if (!=:bool var(y) 0:int) (return var(y)))))
  0:int
```

```stdout
100
caught
```
