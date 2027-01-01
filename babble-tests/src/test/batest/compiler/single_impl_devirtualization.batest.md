# Single-Implementation Interface Devirtualization

References: BIP096-I3, InterfaceUnboxSpecializer

## Exported sealed single vs multi implementor devirtualization

```babble
# skip interpreter-lean: unsupported: 'interface', 'record', and module imports
export def S1 = sealed interface ( def f: fn (): int )
export def A = class () implements S1 ( def f = fn (): int -> (10) )
export def S2 = sealed interface ( def g: fn (): int )
export def B = class () implements S2 ( def g = fn (): int -> (1) )
export def C = class () implements S2 ( def g = fn (): int -> (2) )
def go = fn (a: S1, b: S2): int -> (a.f() + b.g())
assert(go(A(), C()) == 12)
```

```hir
;; hir -O0 fn=go
fn go (a:obj, b:obj) -> int {pure unique}
  (+:int (call-iface var(a).f) (call-iface var(b).g))
```

```hir
;; hir -O1 fn=go
fn go (a:obj, b:obj) -> int {pure unique}
  (+:int (call-iface var(b).g) 10:int)
```

```hir
;; hir -O2 fn=go
fn go (a:obj, b:obj) -> int {pure unique}
  (+:int (call-iface var(b).g) 10:int)
```

## Single-impl interface default method, named reorder, and optional bailouts

```babble
# skip verifier-lean: outside the fragment: named arguments of an unknown function
def SI = interface (
    def g: fn (a: int, b: int): int
    def d = fn (a: int): int -> ( a + 1 )
    def opt = fn (a: int, k: int = 2): int -> ( a * k )
)
def SO = class () implements SI ( def g = fn (a: int, b: int): int -> ( a * 10 + b ) )
def goBail = fn (x: SI): int -> ( x.g(b: 3, a: 1) + x.d(2) + x.opt(4) )
assert(goBail(SO()) == 24)
```

```hir
;; hir -O0 fn=goBail
fn goBail (x:obj) -> int {pure unique}
  (+:int (+:int (call-iface var(x).g 3:int 1:int) (call-iface var(x).d 2:int)) (call-iface var(x).opt 4:int))
```

```hir
;; hir -O1 fn=goBail
fn goBail (x:obj) -> int {pure unique}
  (+:int (+:int (call-iface var(x).g 3:int 1:int) (call-iface var(x).d 2:int)) (call-iface var(x).opt 4:int))
```

```hir
;; hir -O2 fn=goBail
fn goBail (x:obj) -> int {pure unique}
  (+:int (+:int (call-iface var(x).g 3:int 1:int) (call-iface var(x).d 2:int)) (call-iface var(x).opt 4:int))
```

## Single-impl devirtualization on immutable and mutable top-level bindings

```babble
def SOnly = interface ( def k: fn (): int )
def SK = class () implements SOnly ( def k = fn (): int -> ( 7 ) )
def topK: SOnly = SK()
var mutK: SOnly = SK()
mutK = SK()
def runTop = fn volatile (): int -> ( topK.k() + mutK.k() )
assert(runTop() == 14)
```

```hir
;; hir -O0 fn=runTop
fn runTop () -> int {volatile unique}
  (+:int (call-iface name(topK).k) (call-iface name(mutK).k))
```

```hir
;; hir -O1 fn=runTop
fn runTop () -> int {volatile unique}
  (+:int (call-iface name(mutK).k) 7:int)
```

```hir
;; hir -O2 fn=runTop
fn runTop () -> int {volatile unique}
  (+:int (call-iface name(mutK).k) 7:int)
```

## Single-impl devirtualization on record this

```babble
def RI1 = interface ( def a: fn (): int; def b: fn (): int )
def RRec = record (x: int) implements RI1 (
    def a = fn (): int -> ( this.x )
    def b = fn (): int -> ( def r: RI1 = this; r.a() + 1 )
)
def goRec = fn (r: RI1): int -> ( r.b() )
assert(goRec(RRec(3)) == 4)
```

```hir
;; hir -O0 fn=goRec
fn goRec (r:obj) -> int {pure unique}
  (call-iface var(r).b)
```

```hir
;; hir -O1 fn=goRec
fn goRec (r:obj) -> int {nothrow unique}
  (block
    (def r#2 var(r#1))
    (+:int (get-field var(r#2).x) 1:int))
```

```hir
;; hir -O2 fn=goRec
fn goRec (r:obj) -> int {nothrow unique}
  (+:int (get-field var(r).x) 1:int)
```

## Single-impl devirtualization on class field initializer

```babble
def CI1 = interface ( def m: fn (): int )
def CImpl = class (v0: int) implements CI1 (
    def m = fn (): int -> ( v0 )
    def initVal = (def i: CI1 = this; i.m())
)
def goInit = fn (c: CImpl): int -> ( c.initVal )
assert(goInit(CImpl(4)) == 4)
```

```hir
;; hir -O0 fn=goInit
fn goInit (c:obj) -> int {pure unique}
  (get-field var(c).initVal)
```

```hir
;; hir -O1 fn=goInit
fn goInit (c:obj) -> int {pure unique}
  (get-field var(c).initVal)
```

```hir
;; hir -O2 fn=goInit
fn goInit (c:obj) -> int {pure unique}
  (get-field var(c).initVal)
```

## Sealed vs Exported Single-Impl Interfaces

```babble
# babble module=si_exp_lib.ba
export def ExpI = interface ( def exm: fn (int): int )
export def ExpImpl = class () implements ExpI ( def exm = fn (x: int): int -> (x + 1) )
```

```babble
# skip interpreter-lean: unsupported: 'interface', 'record', and module imports
def ex = import("si_exp_lib.ba")
def SI = sealed interface (
    def sm: fn (int): int
    def dm = fn (x: int): int -> (x + 1)
)
def S1 = class () implements SI ( def sm = fn (x: int): int -> (x + 2) )
def runSE = fn (n: int, a: SI, b: ex.ExpI): int -> (
    if n < 0 then (return recurse(0, a, b))
    a.sm(n) + a.dm(n) + b.exm(n)
)
assert(runSE(3, S1(), ex.ExpImpl()) == 13)
```

```hir
;; hir -O0 fn=runSE
fn runSE (n:int, a:obj, b:obj) -> int {pure unique}
  (if (<:bool var(n) 0:int) (block (return (tail-call runSE 0:int var(a) var(b)))))
  (+:int (+:int (call-iface var(a).sm var(n)) (call-iface var(a).dm var(n))) (call-iface var(b).exm var(n)))
```

```hir
;; hir -O1 fn=runSE
fn runSE (n:int, a:obj, b:obj) -> int {pure unique}
  (if (<:bool var(n) 0:int) (return (tail-call runSE 0:int var(a) var(b))))
  (+:int (+:int (+:int var(n) 2:int) (call-iface var(a).dm var(n))) (call-iface var(b).exm var(n)))
```

```hir
;; hir -O2 fn=runSE
fn runSE (n:int, a:obj, b:obj) -> int {pure unique}
  (if (<:bool var(n) 0:int) (return (tail-call runSE 0:int var(a) var(b))))
  (+:int (+:int (+:int var(n) 2:int) (call-iface var(a).dm var(n))) (call-iface var(b).exm var(n)))
```
