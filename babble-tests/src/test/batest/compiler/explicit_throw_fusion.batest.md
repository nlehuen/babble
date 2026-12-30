# Explicit throw fusion: loops that throw themselves still fuse

References: BIP096-D4, BIP096-I5, org.babblelang.opt.hir.HirPipelineLifter, org.babblelang.opt.hir.HirPipelineAnalysis

The constructor of a Java exception is assumed to terminate, and the one of a Babble record or class is
checked. A loop that contains such a `throw` fuses like a loop that calls a throwing helper.

## A mapped value that may throw fuses

```babble
# skip interpreter-lean: expects a front-end error
def f = fn (xs: const list of int): int -> (
    def tmp = list of int ()
    for x in xs do (tmp.add(if x < 0 then (throw exception("bad " + x)) else (x * 2)))
    var s = 0
    for y in tmp do (s += y)
    s
)
println(f(list(2, 3, 4)))
f(list(1, -5))
```

```hir
;; hir -O2 fn=f
fn f (xs:obj) -> int {pure unique}
  (def s 0:int)
  (for x in var(xs)
    (block
      (def y#0 (if (<:bool var(x) 0:int) (throw (jnew BabbleException (+:obj "bad " var(x)))) (*:int var(x) 2:int)))
      (set s += var(y#0))))
  var(s)
```

```stdout
18
```

```error
bad -5
```

## A guard in the producer fuses

```babble
# skip interpreter-lean: expects a front-end error
def f = fn (xs: const list of int): int -> (
    def tmp = list of int ()
    for x in xs do (
        if x < 0 then (throw exception("bad " + x))
        tmp.add(x * 2)
    )
    var s = 0
    for y in tmp do (s += y)
    s
)
println(f(list(2, 3, 4)))
f(list(1, -5))
```

```hir
;; hir -O2 fn=f
fn f (xs:obj) -> int {pure unique}
  (def s 0:int)
  (for x in var(xs)
    (block
      (block
        (if (<:bool var(x) 0:int) (throw (jnew BabbleException (+:obj "bad " var(x)))) true:bool)
        (block
          (def y#0 (*:int var(x) 2:int))
          (box (set s += var(y#0)))))))
  var(s)
```

```stdout
18
```

```error
bad -5
```

## Guards in both loops may raise either exception

```babble
# skip interpreter-lean: unsupported: 'list'
def f = fn (xs: const list of int): int -> (
    def tmp = list of int ()
    for x in xs do (
        if x < 0 then (throw exception("bad"))
        tmp.add(x * 2)
    )
    var s = 0
    for y in tmp do (
        if y > 100 then (throw exception("big"))
        s += y
    )
    s
)
println(f(list(2, 3, 4)))
f(list(100, -5))
```

```hir
;; hir -O2 fn=f
fn f (xs:obj) -> int {pure unique}
  (def s 0:int)
  (for x in var(xs)
    (block
      (block
        (if (<:bool var(x) 0:int) (throw (jnew BabbleException "bad")) true:bool)
        (block
          (def y#0 (*:int var(x) 2:int))
          (if (>:bool var(y#0) 100:int) (throw (jnew BabbleException "big")))
          (box (set s += var(y#0)))))))
  var(s)
```

```stdout
18
```

```error-any
bad
big
```

## A guard in the consumer fuses

```babble
# skip interpreter-lean: unsupported: 'list'
def f = fn (xs: const list of int): int -> (
    def tmp = list of int ()
    for x in xs do (tmp.add(x * 2))
    var s = 0
    for y in tmp do (
        if y > 100 then (throw exception("big"))
        s += y
    )
    s
)
println(f(list(2, 3, 4)))
f(list(1, 100))
```

```hir
;; hir -O2 fn=f
fn f (xs:obj) -> int {pure unique}
  (def s 0:int)
  (for x in var(xs)
    (block
      (def y#0 (*:int var(x) 2:int))
      (if (>:bool var(y#0) 100:int) (throw (jnew BabbleException "big")))
      (set s += var(y#0))))
  var(s)
```

```stdout
18
```

```error
big
```

## A thrown record fuses

```babble
# skip interpreter-lean: unsupported: 'list'
def Bad = record (at: int)
def f = fn (xs: const list of int): int -> (
    def tmp = list of int ()
    for x in xs do (tmp.add(if x < 0 then (throw Bad(x)) else (x * 2)))
    var s = 0
    for y in tmp do (s += y)
    s
)
println(f(list(2, 3, 4)))
println(try (f(list(1, -5))) catch e: Bad (e.at))
```

```hir
;; hir -O0 fn=f
fn f (xs:obj) -> int {pure unique}
  (def tmp (core-new list))
  (for x in var(xs)
    (block
      (jcall List.add var(tmp) (if (<:bool var(x) 0:int) (block (throw (record-new Bad var(x)))) (block (*:int var(x) 2:int))))))
  (def s 0:int)
  (for y in var(tmp)
    (block
      (set s += var(y))))
  var(s)
```

```hir
;; hir -O1 fn=f
fn f (xs:obj) -> int {pure unique}
  (def tmp (core-new list))
  (for x in var(xs)
    (block
      (jcall List.add var(tmp) (if (<:bool var(x) 0:int) (throw (record-new Bad var(x))) (*:int var(x) 2:int)))))
  (def s 0:int)
  (for y in var(tmp)
    (block
      (set s += var(y))))
  var(s)
```

```hir
;; hir -O2 fn=f
fn f (xs:obj) -> int {pure unique}
  (def s 0:int)
  (for x in var(xs)
    (block
      (def y#0 (if (<:bool var(x) 0:int) (throw (record-new Bad var(x))) (*:int var(x) 2:int)))
      (set s += var(y#0))))
  var(s)
```

```stdout
18
-5
```

## A thrown class with a pure constructor fuses

```babble
# skip interpreter-lean: unsupported: 'list'
def Bad = class (def at: int) (var twice: int = 0; init (this.twice = 2 * this.at))
def f = fn (xs: const list of int): int -> (
    def tmp = list of int ()
    for x in xs do (tmp.add(if x < 0 then (throw Bad(x)) else (x * 2)))
    var s = 0
    for y in tmp do (s += y)
    s
)
println(f(list(2, 3, 4)))
println(try (f(list(1, -5))) catch e: Bad (e.twice))
```

```hir
;; hir -O0 fn=f
fn f (xs:obj) -> int {pure unique}
  (def tmp (core-new list))
  (for x in var(xs)
    (block
      (jcall List.add var(tmp) (if (<:bool var(x) 0:int) (block (throw (direct-new Bad var(x)))) (block (*:int var(x) 2:int))))))
  (def s 0:int)
  (for y in var(tmp)
    (block
      (set s += var(y))))
  var(s)
```

```hir
;; hir -O1 fn=f
fn f (xs:obj) -> int {pure unique}
  (def tmp (core-new list))
  (for x in var(xs)
    (block
      (jcall List.add var(tmp) (if (<:bool var(x) 0:int) (throw (direct-new Bad var(x))) (*:int var(x) 2:int)))))
  (def s 0:int)
  (for y in var(tmp)
    (block
      (set s += var(y))))
  var(s)
```

```hir
;; hir -O2 fn=f
fn f (xs:obj) -> int {pure unique}
  (def s 0:int)
  (for x in var(xs)
    (block
      (def y#0 (if (<:bool var(x) 0:int) (throw (direct-new Bad var(x))) (*:int var(x) 2:int)))
      (set s += var(y#0))))
  var(s)
```

```stdout
18
-10
```

## A thrown Java exception fuses

```babble
# skip babblebabble: uses Java classes
# skip wasm: not portable: java.lang.IllegalArgumentException
# skip interpreter-lean: unsupported: 'list'
def f = fn (xs: const list of int): int -> (
    def tmp = list of int ()
    for x in xs do (tmp.add(if x < 0 then (throw java.lang.IllegalArgumentException("bad " + x)) else (x * 2)))
    var s = 0
    for y in tmp do (s += y)
    s
)
println(f(list(2, 3, 4)))
println(try (f(list(1, -5))) catch e: java.lang.IllegalArgumentException (e.getMessage()))
```

```hir
;; hir -O0 fn=f
fn f (xs:obj) -> int {pure unique}
  (def tmp (core-new list))
  (for x in var(xs)
    (block
      (jcall List.add var(tmp) (if (<:bool var(x) 0:int) (block (throw (jnew IllegalArgumentException (+:obj "bad " var(x))))) (block (*:int var(x) 2:int))))))
  (def s 0:int)
  (for y in var(tmp)
    (block
      (set s += var(y))))
  var(s)
```

```hir
;; hir -O1 fn=f
fn f (xs:obj) -> int {pure unique}
  (def tmp (core-new list))
  (for x in var(xs)
    (block
      (jcall List.add var(tmp) (if (<:bool var(x) 0:int) (throw (jnew IllegalArgumentException (+:obj "bad " var(x)))) (*:int var(x) 2:int)))))
  (def s 0:int)
  (for y in var(tmp)
    (block
      (set s += var(y))))
  var(s)
```

```hir
;; hir -O2 fn=f
fn f (xs:obj) -> int {pure unique}
  (def s 0:int)
  (for x in var(xs)
    (block
      (def y#0 (if (<:bool var(x) 0:int) (throw (jnew IllegalArgumentException (+:obj "bad " var(x)))) (*:int var(x) 2:int)))
      (set s += var(y#0))))
  var(s)
```

```stdout
18
bad -5
```

## A constructor that may not terminate keeps both loops

```babble
# skip interpreter-lean: unsupported: 'list'
def Bad = record (at: int) (init (var i = this.at; while i != 0 do (i = i - 2)))
def f = fn (xs: const list of int): int -> (
    def tmp = list of int ()
    for x in xs do (tmp.add(if x < 0 then (throw Bad(x)) else (x * 2)))
    var s = 0
    for y in tmp do (s += y)
    s
)
println(f(list(2, 3, 4)))
```

```hir
;; hir -O0 fn=f
fn f (xs:obj) -> int {pure unique}
  (def tmp (core-new list))
  (for x in var(xs)
    (block
      (jcall List.add var(tmp) (if (<:bool var(x) 0:int) (block (throw (record-new Bad var(x)))) (block (*:int var(x) 2:int))))))
  (def s 0:int)
  (for y in var(tmp)
    (block
      (set s += var(y))))
  var(s)
```

```hir
;; hir -O1 fn=f
fn f (xs:obj) -> int {pure unique}
  (def tmp (core-new list))
  (for x in var(xs)
    (block
      (jcall List.add var(tmp) (if (<:bool var(x) 0:int) (throw (record-new Bad var(x))) (*:int var(x) 2:int)))))
  (def s 0:int)
  (for y in var(tmp)
    (block
      (set s += var(y))))
  var(s)
```

```hir
;; hir -O2 fn=f
fn f (xs:obj) -> int {pure unique}
  (def tmp (core-new list))
  (for x in var(xs)
    (block
      (jcall List.add var(tmp) (if (<:bool var(x) 0:int) (throw (record-new Bad var(x))) (*:int var(x) 2:int)))))
  (def s 0:int)
  (for y in var(tmp)
    (block
      (set s += var(y))))
  var(s)
```

```stdout
18
```

## A thrown exception with a cause fuses

```babble
# skip babblebabble: uses Java classes
# skip wasm: not portable: java.lang.IllegalStateException
# skip interpreter-lean: unsupported: 'list'
def f = fn (xs: const list of int): int -> (
    def tmp = list of int ()
    for x in xs do (
        if x < 0 then (throw java.lang.IllegalStateException("bad", exception("cause")))
        tmp.add(x * 2)
    )
    var s = 0
    for y in tmp do (s += y)
    s
)
println(f(list(2, 3, 4)))
```

```hir
;; hir -O0 fn=f
fn f (xs:obj) -> int {pure unique}
  (def tmp (core-new list))
  (for x in var(xs)
    (block
      (if (<:bool var(x) 0:int) (block (throw (jnew IllegalStateException "bad" (jnew BabbleException "cause")))))
      (jcall List.add var(tmp) (*:int var(x) 2:int))))
  (def s 0:int)
  (for y in var(tmp)
    (block
      (set s += var(y))))
  var(s)
```

```hir
;; hir -O1 fn=f
fn f (xs:obj) -> int {pure unique}
  (def tmp (core-new list))
  (for x in var(xs)
    (block
      (if (<:bool var(x) 0:int) (throw (jnew IllegalStateException "bad" (jnew BabbleException "cause"))))
      (jcall List.add var(tmp) (*:int var(x) 2:int))))
  (def s 0:int)
  (for y in var(tmp)
    (block
      (set s += var(y))))
  var(s)
```

```hir
;; hir -O2 fn=f
fn f (xs:obj) -> int {pure unique}
  (def s 0:int)
  (for x in var(xs)
    (block
      (block
        (if (<:bool var(x) 0:int) (throw (jnew IllegalStateException "bad" (jnew BabbleException "cause"))) true:bool)
        (block
          (def y#0 (*:int var(x) 2:int))
          (box (set s += var(y#0)))))))
  var(s)
```

```stdout
18
```
