# Native C++17 structured parallel fork-join and std/parallel overlays

References: BIP050-I3, BIP050-D7, BIP043, BIP051-D4

## Structured parallel (...) then (...) lowers to babble::rt::parallel_invoke (BIP050-D7)

```babble
;; skip interpreter-lean: unsupported: 'parallel'
def compute = fn (n: int): int -> (
    parallel (
        def left = n * 10
        def right = n + 5
    ) then (left + right)
)
println(compute(4))
```

```stdout
49
```

```hir
;; hir -O0 fn=compute
fn compute (n:int) -> int {nothrow unique}
  (parallel
    (branch left (*:int var(n) 10:int))
    (branch right (+:int var(n) 5:int))
    (then
      (+:int var(left) var(right))))
```

```hir
;; hir -O1 fn=compute
fn compute (n:int) -> int {nothrow unique}
  (parallel
    (branch left (*:int var(n) 10:int))
    (branch right (+:int var(n) 5:int))
    (then
      (+:int var(left) var(right))))
```

```hir
;; hir -O2 fn=compute
fn compute (n:int) -> int {nothrow unique}
  (parallel
    (branch left (*:int var(n) 10:int))
    (branch right (+:int var(n) 5:int))
    (then
      (+:int var(left) var(right))))
```

```cpp
// cpp -O1,-O2 check fn=compute
contains babble::rt::parallel_invoke
```

## Nested parallel (...) with std/parallel range reduction (BIP050-I3)

```babble
;; skip interpreter-lean: unsupported: 'parallel'
def par = import("std/parallel")
def nested = parallel (
    def x = parallel (def p = 7; def q = 8) then (p * q)
    def y = par.reduce(1..20, 100, fn (u: int, v: int): int -> (u + v), threads: 3, chunkSize: 4)
) then (x + y)
println(nested)
```

```stdout
366
```

```hir
;; hir -O0 module
module <main>
  top-level:
    (def par (call name(import) "std/parallel"))
    (def nested
      (parallel
        (branch x (parallel
            (branch p 7:int)
            (branch q 8:int)
            (then
              (*:int var(p) var(q)))))
        (branch y (call (overload-select #0 (export name(par).reduce)) (range .. 1:int 20:int) 100:int (fn-ref <anon#0>) threads=3:int chunkSize=4:int))
        (then
          (+:int var(x) var(y)))))
    (call name(println) name(nested))
  fn <anon> (u:int, v:int) -> int {nothrow commutative associative unique}
    (+:int var(u) var(v))
```

```hir
;; hir -O1 module
module <main>
  top-level:
    (def par (call name(import) "std/parallel"))
    (def nested
      (parallel
        (branch x (parallel
            (branch p 7:int)
            (branch q 8:int)
            (then
              (*:int var(p) var(q)))))
        (branch y (call (overload-select #0 (export name(par).reduce)) (range .. 1:int 20:int) 100:int (fn-ref <anon#0>) threads=3:int chunkSize=4:int))
        (then
          (+:int var(x) var(y)))))
    (call name(println) name(nested))
  fn <anon> (u:int, v:int) -> int {nothrow commutative associative unique}
    (+:int var(u) var(v))
```

```hir
;; hir -O2 module
module <main>
  top-level:
    (def par (call name(import) "std/parallel"))
    (def nested
      (parallel
        (branch x (parallel
            (branch p 7:int)
            (branch q 8:int)
            (then
              (*:int var(p) var(q)))))
        (branch y (call (overload-select #0 (export name(par).reduce)) (range .. 1:int 20:int) 100:int (fn-ref <anon#0>) threads=3:int chunkSize=4:int))
        (then
          (+:int var(x) var(y)))))
    (call name(println) name(nested))
  fn <anon> (u:int, v:int) -> int {nothrow commutative associative unique}
    (+:int var(u) var(v))
```

```cpp
// cpp -O1,-O2 check module
contains babble::rt::par_reduce_range_direct
```

## std/parallel combinators across unboxed POD record arrays (BIP050-I3)

```babble
;; skip interpreter-lean: unsupported: 'record'
def par = import("std/parallel")
def Pair = record (a: int, b: int) ()
def pairs = (array of Pair).of(Pair(1, 2), Pair(3, 4), Pair(5, 6))
par.mapInPlace(pairs, fn (p: Pair): Pair -> (Pair(p.a + 10, p.b + 10)), threads: 2, chunkSize: 1)
println(par.map(pairs, fn (p: Pair): int -> (p.a + p.b), threads: 2, chunkSize: 1))
```

```stdout
[23, 27, 31]
```

```hir
;; hir -O0 module
module <main>
  top-level:
    (def par (call name(import) "std/parallel"))
    (def Pair (class-ref Pair))
    (def pairs (array-new OF (record-new Pair 1:int 2:int) (record-new Pair 3:int 4:int) (record-new Pair 5:int 6:int)))
    (call (overload-select #1 (export name(par).mapInPlace)) name(pairs) (fn-ref <anon#0>) threads=2:int chunkSize=1:int)
    (call name(println) (call (overload-select #2 (export name(par).map)) name(pairs) (fn-ref <anon#1>) threads=2:int chunkSize=1:int))
  fn <anon> (p:obj) -> obj {nothrow unique}
    (record-new Pair (+:int (get-field var(p).a) 10:int) (+:int (get-field var(p).b) 10:int))
  fn <anon> (p:obj) -> int {nothrow unique}
    (+:int (get-field var(p).a) (get-field var(p).b))
  record Pair (a:int, b:int)
```

```hir
;; hir -O1 module
module <main>
  top-level:
    (def par (call name(import) "std/parallel"))
    (def Pair (class-ref Pair))
    (def pairs (array-new OF (record-new Pair 1:int 2:int) (record-new Pair 3:int 4:int) (record-new Pair 5:int 6:int)))
    (call (overload-select #1 (export name(par).mapInPlace)) name(pairs) (fn-ref <anon#0>) threads=2:int chunkSize=1:int)
    (call name(println) (call (overload-select #2 (export name(par).map)) name(pairs) (fn-ref <anon#1>) threads=2:int chunkSize=1:int))
  fn <anon> (p:obj) -> obj {nothrow unique}
    (record-new Pair (+:int (get-field var(p).a) 10:int) (+:int (get-field var(p).b) 10:int))
  fn <anon> (p:obj) -> int {nothrow unique}
    (+:int (get-field var(p).a) (get-field var(p).b))
  record Pair (a:int, b:int)
```

```hir
;; hir -O2 module
module <main>
  top-level:
    (def par (call name(import) "std/parallel"))
    (def Pair (class-ref Pair))
    (def pairs (array-new OF (record-new Pair 1:int 2:int) (record-new Pair 3:int 4:int) (record-new Pair 5:int 6:int)))
    (call (overload-select #1 (export name(par).mapInPlace)) name(pairs) (fn-ref <anon#0>) threads=2:int chunkSize=1:int)
    (call name(println) (call (overload-select #2 (export name(par).map)) name(pairs) (fn-ref <anon#1>) threads=2:int chunkSize=1:int))
  fn <anon> (p:obj) -> obj {nothrow unique}
    (record-new Pair (+:int (get-field var(p).a) 10:int) (+:int (get-field var(p).b) 10:int))
  fn <anon> (p:obj) -> int {nothrow unique}
    (+:int (get-field var(p).a) (get-field var(p).b))
  record Pair (a:int, b:int)
```

```cpp
// cpp -O1,-O2 check module
contains babble::rt::par_map_inplace_seq
contains babble::rt::par_map_seq
```

## parallel (...) propagates branch exception cleanly across threads (BIP050-D7)

```babble
;; skip interpreter-lean: unsupported: 'parallel'
def failBranch = fn (n: int): int -> (
    if n < 0 then (throw exception("neg:" + string(n))) else (n * 2)
)
def caught = try (
    parallel (
        def a = failBranch(10)
        def b = failBranch(-3)
    ) then (a + b)
) catch e: exception then (
    assert(e.getSuppressed().size() == 0)
    -99
)
println(caught)
```

```stdout
-99
```

```hir
;; hir -O0 module
module <main>
  top-level:
    (def failBranch (fn-ref failBranch))
    (block
      (def $try0
        (try
          (block
            (parallel
              (branch a (call-fn failBranch 10:int))
              (branch b (call-fn failBranch -3:int))
              (then
                (+:int var(a) var(b)))))
          (catch e:java|org.babblelang.runtime.jvm.BabbleException|org.babblelang.runtime.jvm.BabbleException
            (call name(assert) (==:bool (array-op SIZE (jcall Throwable.getSuppressed var(e))) 0:int))
            -99:int)))
      (def caught var($try0)))
    (call name(println) name(caught))
  fn failBranch (n:int) -> int {pure unique}
    (if (<:bool var(n) 0:int) (block (throw (jnew BabbleException (+:obj "neg:" (call name(string) var(n)))))) (block (*:int var(n) 2:int)))
```

```hir
;; hir -O1 module
module <main>
  top-level:
    (def failBranch (fn-ref failBranch))
    (block
      (def $try0
        (try
          (block
            (parallel
              (branch a 20:int)
              (branch b (if true:bool (throw (jnew BabbleException (+:obj "neg:" (call name(string) -3:int)))) -6:int))
              (then
                (+:int var(a) var(b)))))
          (catch e:java|org.babblelang.runtime.jvm.BabbleException|org.babblelang.runtime.jvm.BabbleException
            (call name(assert) (==:bool (array-op SIZE (jcall Throwable.getSuppressed var(e))) 0:int))
            -99:int)))
      (def caught var($try0)))
    (call name(println) name(caught))
  fn failBranch (n:int) -> int {pure unique}
    (if (<:bool var(n) 0:int) (throw (jnew BabbleException (+:obj "neg:" (call name(string) var(n))))) (*:int var(n) 2:int))
```

```hir
;; hir -O2 module
module <main>
  top-level:
    (def failBranch (fn-ref failBranch))
    (block
      (def $try0
        (try
          (block
            (parallel
              (branch a 20:int)
              (branch b (if true:bool (throw (jnew BabbleException (+:obj "neg:" (call name(string) -3:int)))) -6:int))
              (then
                (+:int var(a) var(b)))))
          (catch e:java|org.babblelang.runtime.jvm.BabbleException|org.babblelang.runtime.jvm.BabbleException
            (call name(assert) (==:bool (array-op SIZE (jcall Throwable.getSuppressed var(e))) 0:int))
            -99:int)))
      (def caught var($try0)))
    (call name(println) name(caught))
  fn failBranch (n:int) -> int {pure unique}
    (if (<:bool var(n) 0:int) (throw (jnew BabbleException (+:obj "neg:" (call name(string) var(n))))) (*:int var(n) 2:int))
```

```cpp
// cpp -O1,-O2 check module
contains babble::bb_exc_get_suppressed
```
