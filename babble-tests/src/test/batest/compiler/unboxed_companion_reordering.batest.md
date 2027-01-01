# Unboxed-Record Interface Companion Edge Cases

References: BIP096-I3, InterfaceUnboxSpecializer

## Unboxed Companion: Other Var Reassigned in Later Arg

```babble
# skip interpreter-lean: unsupported: 'record' and 'interface'
def P = record (a: int, b: int)
def RI = interface (def m: fn (P, P, int): int)
def R1 = class () implements RI (def m = fn (p: P, q: P, k: int): int -> (p.a + q.b + k))
def R2 = class () implements RI (def m = fn (p: P, q: P, k: int): int -> (p.b * q.a + k))
def go = fn (c: RI): int -> (var p = P(1, 2); var q = 0; c.m(p, (q = 1; p = P(3, 4); freeze(p)), 1) + q)
assert(go(R1()) == 7)
```

```hir
;; hir -O0 fn=go
fn go (c:obj) -> int {pure unique}
  (def p (record-new P 1:int 2:int))
  (def q 0:int)
  (+:int (call-iface var(c).m var(p) (block
        (set q 1:int)
        (set p (record-new P 3:int 4:int))
        (freeze var(p))) 1:int) var(q))
```

```hir
;; hir -O1 fn=go
fn go (c:obj) -> int {pure unique}
  (def p (record-new P 1:int 2:int))
  (+:int (call-iface var(c).m var(p) (block
        (set q 1:int)
        (set p (record-new P 3:int 4:int))
        (freeze var(p))) 1:int) var(q))
```

```hir
;; hir -O2 fn=go
fn go (c:obj) -> int {pure unique}
  (def p (record-new P 1:int 2:int))
  (+:int (call-iface var(c).m var(p) (block
        (set p (record-new P 3:int 4:int))
        (freeze var(p))) 1:int) 1:int)
```

## Unboxed Companion: Named Reorder, Record Ctor Reorder, Generic Return

```babble
# skip verifier-lean: outside the fragment: named arguments of an unknown function
def P = record (a: int, b: int)
def I of T = interface (def m: fn (k: int, p: P): T)
def A = class () implements I of int (def m = fn (k: int, p: P): int -> (k + p.a))
def B = class () implements I of int (def m = fn (k: int, p: P): int -> (k + p.b))
def goG = fn (x: I of int): int -> (x.m(p: P(b: 3, a: 2), k: 1))
assert(goG(A()) + goG(B()) == 7)
```

```hir
;; hir -O0 fn=goG
fn goG (x:obj) -> int {pure unique}
  (call-iface var(x).m (record-new P 3:int 2:int) 1:int)
```

```hir
;; hir -O1 fn=goG
fn goG (x:obj) -> int {pure unique}
  (call-iface var(x).m (record-new P 3:int 2:int) 1:int)
```

```hir
;; hir -O2 fn=goG
fn goG (x:obj) -> int {pure unique}
  (call-iface var(x).m (record-new P 3:int 2:int) 1:int)
```

## Unboxed Companion: Two Impl Named Reorder Non-Generic

```babble
# skip verifier-lean: outside the fragment: named arguments of an unknown function
def P = record (a: int, b: int)
def I = interface (def m: fn (a: P, k: int): int; def s: fn (int): int)
def A = class () implements I (def m = fn (a: P, k: int): int -> (a.a); def s = fn (n: int): int -> (n))
def B = class () implements I (def m = fn (a: P, k: int): int -> (a.b); def s = fn (n: int): int -> (n))
def g = fn (x: I): int -> (x.m(k: 2, a: P(b: 4, a: 3)) + x.s(1))
assert(g(A()) == 4)
```

```hir
;; hir -O0 fn=g
fn g (x:obj) -> int {pure unique}
  (+:int (call-iface var(x).m 2:int (record-new P 4:int 3:int)) (call-iface var(x).s 1:int))
```

```hir
;; hir -O1 fn=g
fn g (x:obj) -> int {pure unique}
  (+:int (call-iface var(x).m 2:int (record-new P 4:int 3:int)) (call-iface var(x).s 1:int))
```

```hir
;; hir -O2 fn=g
fn g (x:obj) -> int {pure unique}
  (+:int (call-iface var(x).m 2:int (record-new P 4:int 3:int)) (call-iface var(x).s 1:int))
```

## Unboxed Companion: Multi-Impl Optional and Reordered Record

```babble
# skip interpreter-lean: unsupported: 'record' and 'interface'
def P = record (a: int, b: int)
def WI = interface (def r: fn (P, int...): int; def o = fn (p: P, k: int = 1): int -> (p.a + k))
def W1 = class () implements WI (def r = fn (p: P, xs: int...): int -> (p.a))
def W2 = class () implements WI (def r = fn (p: P, xs: int...): int -> (p.b))
def goW = fn (w: WI): int -> (w.r(P(b: 1, a: 2), 3) + w.o(P(b: 2, a: 3)))
assert(goW(W2()) == 5)
```

```hir
;; hir -O0 fn=goW
fn goW (w:obj) -> int {pure unique}
  (+:int (call-iface var(w).r (record-new P 1:int 2:int) 3:int) (call-iface var(w).o (record-new P 2:int 3:int)))
```

```hir
;; hir -O1 fn=goW
fn goW (w:obj) -> int {pure unique}
  (+:int (call-iface var(w).r (record-new P 1:int 2:int) 3:int) (call-iface var(w).o (record-new P 2:int 3:int)))
```

```hir
;; hir -O2 fn=goW
fn goW (w:obj) -> int {pure unique}
  (+:int (call-iface var(w).r (record-new P 1:int 2:int) 3:int) (call-iface var(w).o (record-new P 2:int 3:int)))
```

## Unboxed Companion: Dual Interface, Mut Method, and Default Impl

```babble
def P = record (a: int, b: int)
def DA = interface (def fa = fn (p: P): int -> (p.a))
def DB = interface (def fb: fn mut (P): int)
def D1 = class () implements DA, DB (def fb = fn mut (p: P): int -> (p.b))
def D2 = class () implements DA, DB (def fb = fn mut (p: P): int -> (p.b + 1))
def goD = fn (x: DA, y: mut DB): int -> (x.fa(P(2, 3)) + y.fb(P(4, 5)))
assert(goD(D1(), D2()) == 8)
```

```hir
;; hir -O0 fn=goD
fn goD (x:obj, y:obj) -> int {unique}
  (+:int (call-iface var(x).fa (record-new P 2:int 3:int)) (call-iface var(y).fb (record-new P 4:int 5:int)))
```

```hir
;; hir -O1 fn=goD
fn goD (x:obj, y:obj) -> int {unique}
  (+:int (call-iface var(x).fa$u0 2:int 3:int) (call-iface var(y).fb$u0 4:int 5:int))
```

```hir
;; hir -O2 fn=goD
fn goD (x:obj, y:obj) -> int {unique}
  (+:int (call-iface var(x).fa$u0 2:int 3:int) (call-iface var(y).fb$u0 4:int 5:int))
```
