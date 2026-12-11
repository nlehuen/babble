# `babble equivalent` blocks: optimized HIR compared with hand-written Babble

References: `BIP029-D12`. A `;; babble equivalent [-O<levels>] [<target>...]` block holds a Babble program that must compile to the same canonical HIR as its case after the optimizations of each listed level (`-O2` when none is listed), up to what a hand-written program cannot reproduce: local variables are renamed by first occurrence (so compiler temps such as `$licm0` match hand-written names), groupings the emitter ignores (statement blocks, `box`es whose value is discarded) are dissolved, and the source-level effects of function headers are set aside. The equivalent program also runs in every JVM mode and must print the same output and fail with the same error as its case (warnings may differ). Rejected directives and detected mismatches are covered by `BatestEquivalenceTestCase`.

## Constant folding of an arithmetic chain

```babble
def foo = fn (): int -> (1 + 2 + 3)
assert(foo() == 6)
```

```babble
;; babble equivalent
def foo = fn (): int -> (6)
assert(foo() == 6)
```

```hir
;; hir -O0 fn=foo
fn foo () -> int {nothrow unique}
  (+:int (+:int 1:int 2:int) 3:int)
```

```hir
;; hir -O1 fn=foo
fn foo () -> int {nothrow unique}
  6:int
```

## Hoisted loop invariant matches a hand-written local

```babble
;; skip interpreter-lean: unsupported: 'list'
def total = fn (xs: list of int, k: int): int -> (
    var sum = 0
    for x in xs then (sum += x * (k * k + 1))
    sum
)
assert(total(list of int (1, 2), 3) == 30)
```

```babble
;; babble equivalent -O1,-O2 fn=total
def total = fn (xs: list of int, k: int): int -> (
    var sum = 0
    (
        def m = k * k + 1
        for x in xs then (sum += x * m)
    )
    sum
)
```

```hir
;; hir -O0 fn=total
fn total (xs:obj, k:int) -> int {pure unique}
  (def sum 0:int)
  (for x in var(xs)
    (block
      (set sum += (*:int var(x) (+:int (*:int var(k) var(k)) 1:int)))))
  var(sum)
```

## Source effects of the function header are not compared

`guard` calls `expensive` in the source, so the effect checker infers `pure`; the equivalent never calls it and is `nothrow`. Effects are facts about the source, fixed before any optimization: only the optimized code is compared (zoo exhibit `Z1.6`).

```babble
def guard = fn (b: bool, expensive: fn (): bool): bool -> (
    def a = false and expensive()
    def c = true or expensive()
    def d = true and b
    a or (c and d)
)
assert(guard(true, fn (): bool -> (false)))
```

```babble
;; babble equivalent
def guard = fn (b: bool, expensive: fn (): bool): bool -> (b)
assert(guard(true, fn (): bool -> (false)))
```

```hir
;; hir -O0 fn=guard
fn guard (b:bool, expensive:obj) -> bool {pure unique}
  (def a (and false:bool (call var(expensive))))
  (def c (or true:bool (call var(expensive))))
  (def d (and true:bool var(b)))
  (or var(a) (and var(c) var(d)))
```

```hir
;; hir -O1 fn=guard
fn guard (b:bool, expensive:obj) -> bool {pure unique}
  (def d var(b))
  var(d)
```

## Statement grouping is not compared

Global value numbering leaves the common subexpression and its users grouped in a block, which a Babble program cannot write without also grouping them; HIR locals are scoped to the function, so the grouping is not compared (zoo exhibit `Z3.1`).

```babble
;; skip babblebabble: uses Java classes
;; skip interpreter-lean: stuck: No such name: java
def hypot2 = fn (d: double): double -> (
    def a = java.lang.Math.sqrt(d) + 1.0
    def b = java.lang.Math.sqrt(d) * 2.0
    a + b
)
assert(hypot2(4.0) == 7.0)
```

```babble
;; babble equivalent fn=hypot2
def hypot2 = fn (d: double): double -> (
    def cse0 = java.lang.Math.sqrt(d)
    def a = cse0 + 1.0
    def b = cse0 * 2.0
    a + b
)
```

```hir
;; hir -O0 fn=hypot2
fn hypot2 (d:double) -> double {nothrow unique}
  (def a (+:double (jcall Math.sqrt var(d)) 1.0:double))
  (def b (*:double (jcall Math.sqrt var(d)) 2.0:double))
  (+:double var(a) var(b))
```

```hir
;; hir -O1 fn=hypot2
fn hypot2 (d:double) -> double {nothrow unique}
  (def a (+:double (jcall Math.sqrt var(d)) 1.0:double))
  (def b (*:double (jcall Math.sqrt var(d)) 2.0:double))
  (+:double var(a) var(b))
```

## A boxed statement whose value is discarded matches the plain statement

A monotone loop exit (`-O2`) leaves `acc += x` boxed in a branch whose value is dropped; the emitter never boxes it, and the hand-written `break` cannot carry the box (zoo exhibit `Z8.6`).

```babble
def clampPos = fn monotone (x: int): int -> (if x < 0 then (0) else (x))
def sumPrefix = fn (n: int, lim: int): int -> (
    var acc = 0
    for x in 0..n then (if clampPos(x) <= lim then (acc += x))
    acc
)
assert(sumPrefix(10, 3) == 6)
```

```babble
;; babble equivalent fn=sumPrefix
def clampPos = fn monotone (x: int): int -> (if x < 0 then (0) else (x))
def sumPrefix = fn (n: int, lim: int): int -> (
    var acc = 0
    for x in 0..n then (if clampPos(x) <= lim then (acc += x) else (break))
    acc
)
```

```hir
;; hir -O0 fn=sumPrefix
fn sumPrefix (n:int, lim:int) -> int {nothrow unique}
  (def acc 0:int)
  (for-range x .. 0:int var(n)
    (block
      (if (<=:bool (call-fn clampPos var(x)) var(lim)) (box (block (set acc += var(x)))))))
  var(acc)
```

```hir
;; hir -O1 fn=sumPrefix
fn sumPrefix (n:int, lim:int) -> int {nothrow unique}
  (def acc 0:int)
  (for-range x .. 0:int var(n)
    (block
      (if (<=:bool (if (<:bool var(x) 0:int) 0:int var(x)) var(lim)) (box (set acc += var(x))))))
  var(acc)
```

## Hoisting out of a while loop

```babble
def climb = fn (n: int, k: int): int -> (
    var i = 0
    while i < n then (i += k * k + 1)
    i
)
assert(climb(10, 1) == 10)
```

```babble
;; babble equivalent -O1,-O2 fn=climb
def climb = fn (n: int, k: int): int -> (
    var i = 0
    def step = k * k + 1
    while i < n then (i += step)
    i
)
```

```hir
;; hir -O0 fn=climb
fn climb (n:int, k:int) -> int {nothrow unique}
  (def i 0:int)
  (while (<:bool var(i) var(n))
    (block (set i += (+:int (*:int var(k) var(k)) 1:int))))
  var(i)
```

## Folding inside try, catch and finally bodies

```babble
;; skip babblebabble: uses Java classes
;; skip verifier-lean: outside the fragment: typed catch
;; skip compiler-wasm-o0: not portable: java.lang.ArithmeticException
def safeDiv = fn io (x: int): int -> (
    try (
        x // (2 + 1)
    ) catch: java.lang.ArithmeticException then (
        0 - 1
    ) finally (
        println(1 + 1)
    )
)
assert(safeDiv(7) == 2)
```

```babble
;; babble equivalent -O1,-O2
def safeDiv = fn io (x: int): int -> (
    try (x // 3) catch: java.lang.ArithmeticException then (-1) finally (println(2))
)
assert(safeDiv(7) == 2)
```

```stdout
2
```

```hir
;; hir -O0 fn=safeDiv
fn safeDiv (x:int) -> int {io}
  (try
    (block
      (//:int var(x) (+:int 2:int 1:int)))
    (catch _:java|java.lang.ArithmeticException|java.lang.ArithmeticException
      (-:int 0:int 1:int))
    (finally
      (call name(println) (+:int 1:int 1:int))))
```

## Methods are compared through their record

```babble
def Vec = record (x: int, y: int) (
    def sum = fn (): int -> (this.x + this.y * (2 + 3))
)
assert(Vec(1, 2).sum() == 11)
```

```babble
;; babble equivalent -O1,-O2 record=Vec
def Vec = record (x: int, y: int) (
    def sum = fn (): int -> (this.x + this.y * 5)
)
```

```hir
;; hir -O0 fn=Vec.sum
fn Vec.sum () -> int {nothrow unique}
  (+:int (get-this-field x) (*:int (get-this-field y) (+:int 2:int 3:int)))
```
