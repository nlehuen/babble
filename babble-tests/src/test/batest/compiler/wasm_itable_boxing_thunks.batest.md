# WebAssembly 3.0 interface methods that keep a thunk

References: BIP025-I5, BIP025-D7

## Generic interface methods keep a boxing thunk (BIP025-D7)

```babble
def Fold of T = interface (
    def go: fn (x: T): T
)
def Leaf = record (k: int) implements Fold of int (
    def go = fn (x: int): int -> (x + this.k)
)
def Node = class (def a: Fold of int, def b: Fold of int) implements Fold of int (
    def go = fn (x: int): int -> (this.b.go(this.a.go(x * 2)))
)
def t: Fold of int = Node(Node(Leaf(1), Leaf(2)), Leaf(3))
assert(t.go(5) == 26)
```

```hir
;; hir -O0,-O1,-O2 fn=Node.go
fn Node.go (x:int) -> int {pure unique}
  (call-iface (get-this-field b).go (call-iface (get-this-field a).go (*:int var(x) 2:int)))
```

```wat
;; wat -O1 fn=go
(func $M0_fn3_go (type $t1) (param $$this (ref $C0_Leaf)) (param $x i32) (result i32)
  (local $v_$recurse (ref null $Any))
  local.get 1
  local.get 0
  struct.get $C0_Leaf 1
  i32.add
)
(func $M0_fn5_go (type $t2) (param $$this (ref $C1_Node)) (param $x i32) (result i32)
  (local $v_$recurse (ref null $Any))
  (local $$ifRecv0 (ref null $Object))
  (local $$ifRecv1 (ref null $Object))
  (local $$ifArg00 (ref null $Any))
  (local $$ifArg01 (ref null $Any))
  local.get 0
  struct.get $C1_Node 3
  ref.cast (ref $Object)
  local.set 3
  local.get 0
  struct.get $C1_Node 2
  ref.cast (ref $Object)
  local.set 4
  local.get 1
  i32.const 2
  i32.mul
  call $box_int
  local.set 5
  local.get 4
  ref.as_non_null
  local.get 5
  call $dispatch_I0_Fold_go
  local.set 6
  local.get 3
  ref.as_non_null
  local.get 6
  call $dispatch_I0_Fold_go
  i32.const 8
  call $unbox_int
)
(func $dispatch_I0_Fold_go (type $t3) (param $$recv (ref $Object)) (param $$a1 (ref null $Any)) (result (ref null $Any))
  block
    block
      block
        local.get 0
        struct.get $Object 0
        struct.get $VTable 0
        br_table 0 1 2
      end
      local.get 0
      local.get 1
      return_call $thunk_C0_I0_go
    end
    local.get 0
    local.get 1
    return_call $thunk_C1_I0_go
  end
  local.get 0
  local.get 1
  local.get 0
  struct.get $Object 0
  struct.get $VTable 4
  ref.as_non_null
  i32.const 0
  array.get $ITableArr
  ref.cast (ref $ITable_0_Fold)
  struct.get $ITable_0_Fold 0
  return_call_ref $t3
)
(func $thunk_C0_I0_go (type $t3) (param (ref $Object)) (param (ref null $Any)) (result (ref null $Any))
  local.get 0
  ref.cast (ref $C0_Leaf)
  local.get 1
  i32.const 4
  call $unbox_int
  call $M0_fn3_go
  call $box_int
)
(func $thunk_C1_I0_go (type $t3) (param (ref $Object)) (param (ref null $Any)) (result (ref null $Any))
  local.get 0
  ref.cast (ref $C1_Node)
  local.get 1
  i32.const 7
  call $unbox_int
  call $M0_fn5_go
  call $box_int
)
```

## Default parameters keep an adapting thunk (BIP025-D7)

```babble
# skip verifier-lean: outside the fragment: default arguments
def D = interface (
    def f: fn (n: int): int
)
def Z = record (q: int) implements D (
    def f = fn (n: int): int -> (n)
)
def N = class (def c: D) implements D (
    def f = fn (n: int, k: int = 3): int -> (this.c.f(n + k))
)
assert(N(N(Z(0))).f(1) == 7)
```

```hir
;; hir -O0,-O1,-O2 fn=N.f
fn N.f (n:int, k:int=3:int) -> int {pure unique}
  (call-iface (get-this-field c).f (+:int var(n) var(k)))
```

```wat
;; wat -O1 fn=f
(func $M0_fn3_f (type $t1) (param $$thisObj (ref $Object)) (param $n i32) (result i32)
  (local $$this (ref null $C0_Z))
  (local $v_$recurse (ref null $Any))
  local.get 0
  ref.cast (ref $C0_Z)
  local.set 2
  local.get 1
)
(func $M0_fn5_f (type $t2) (param $$this (ref $C1_N)) (param $n i32) (param $k i32) (param $$optMask i32) (result i32)
  (local $v_$recurse (ref null $Any))
  (local $$ifRecv (ref null $Object))
  (local $$ifArg0 i32)
  local.get 3
  i32.const 1
  i32.and
  if
    i32.const 3
    local.set 2
  end
  local.get 0
  struct.get $C1_N 2
  ref.cast (ref $Object)
  local.set 5
  local.get 1
  local.get 2
  i32.add
  local.set 6
  local.get 5
  ref.as_non_null
  local.get 6
  call $dispatch_I0_D_f
)
(func $dispatch_I0_D_f (type $t1) (param $$recv (ref $Object)) (param $$a1 i32) (result i32)
  block
    block
      block
        local.get 0
        struct.get $Object 0
        struct.get $VTable 0
        br_table 0 1 2
      end
      local.get 0
      local.get 1
      return_call $M0_fn3_f
    end
    local.get 0
    local.get 1
    return_call $thunk_C1_I0_f
  end
  local.get 0
  local.get 1
  local.get 0
  struct.get $Object 0
  struct.get $VTable 4
  ref.as_non_null
  i32.const 0
  array.get $ITableArr
  ref.cast (ref $ITable_0_D)
  struct.get $ITable_0_D 0
  return_call_ref $t1
)
(func $thunk_C1_I0_f (type $t1) (param (ref $Object)) (param i32) (result i32)
  local.get 0
  ref.cast (ref $C1_N)
  local.get 1
  i32.const 0
  i32.const 1
  call $M0_fn5_f
)
```
