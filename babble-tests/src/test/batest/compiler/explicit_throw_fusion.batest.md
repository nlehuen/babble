# Explicit throw fusion: loops that throw themselves still fuse

References: BIP096-D4, BIP096-I5, org.babblelang.opt.hir.HirPipelineLifter, org.babblelang.opt.hir.HirPipelineAnalysis

A `throw exception(...)` whose message is text and scalars is pure and terminates, so a loop that contains
one fuses like a loop that calls a throwing helper. Other exceptions keep both loops.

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

## Another exception class keeps both loops

```babble
# skip babblebabble: uses Java classes
# skip wasm: not portable: java.lang.IllegalStateException
# skip interpreter-lean: unsupported: 'list'
def f = fn (xs: const list of int): int -> (
    def tmp = list of int ()
    for x in xs do (
        if x < 0 then (throw java.lang.IllegalStateException("bad"))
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
      (if (<:bool var(x) 0:int) (block (throw (jnew IllegalStateException "bad"))))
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
      (if (<:bool var(x) 0:int) (throw (jnew IllegalStateException "bad")))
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
  (def tmp (core-new list))
  (for x in var(xs)
    (block
      (if (<:bool var(x) 0:int) (throw (jnew IllegalStateException "bad")))
      (jcall List.add var(tmp) (*:int var(x) 2:int))))
  (def s 0:int)
  (for y in var(tmp)
    (block
      (set s += var(y))))
  var(s)
```

```stdout
18
```
