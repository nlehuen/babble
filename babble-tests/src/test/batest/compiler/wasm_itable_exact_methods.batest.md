# WebAssembly 3.0 interface methods without thunks

References: BIP025-I5, BIP025-D7, BIP025-D15

## Exact-match interface methods need no itable thunk (BIP025-D7)

A method whose parameter and return kinds match its interface slot is declared with the slot's signature: it receives `(ref $Object)`, casts `this` once on entry, and the itable holds it directly. A call through the interface calls the slot's dispatcher, which jumps on the receiver's class id straight to that method and reaches the itable (its one `return_call_ref`) only for a class it does not know (BIP025-D15).

```babble
def Tree = interface (
    def sum: fn (depth: int): int
)
def Leaf = record (v: int) implements Tree (
    def sum = fn (depth: int): int -> (this.v * depth)
)
def Node = class (def l: Tree, def r: Tree) implements Tree (
    def sum = fn (depth: int): int -> (this.l.sum(depth + 1) + this.r.sum(depth + 1))
)
def t = Node(Node(Leaf(1), Leaf(2)), Leaf(3))
assert(t.sum(0) == 9)
```

```hir
;; hir -O0,-O1 fn=Node.sum
fn Node.sum (depth:int) -> int {pure unique}
  (+:int (call-iface (get-this-field l).sum (+:int var(depth) 1:int)) (call-iface (get-this-field r).sum (+:int var(depth) 1:int)))
```

```hir
;; hir -O2 fn=Node.sum
fn Node.sum (depth:int) -> int {pure unique}
  (block
    (def $cse0 (+:int var(depth) 1:int))
    (+:int (call-iface (get-this-field l).sum var($cse0)) (call-iface (get-this-field r).sum var($cse0))))
```

```wat
;; wat -O1 fn=sum
(func $M0_fn3_sum (type $t1) (param $$thisObj (ref $Object)) (param $depth i32) (result i32)
    (local $$this (ref null $C0_Leaf))
    (local $v_$recurse (ref null $Any))
    local.get 0
    ref.cast (ref $C0_Leaf)
    local.set 2
    local.get 2
    struct.get $C0_Leaf 1
    local.get 1
    i32.mul
  )
  (func $M0_fn5_sum (type $t1) (param $$thisObj (ref $Object)) (param $depth i32) (result i32)
    (local $$this (ref null $C1_Node))
    (local $v_$recurse (ref null $Any))
    (local $$ifRecv (ref null $Object))
    (local $$ifArg0 i32)
    (local $$ifRecv (ref null $Object))
    (local $$ifArg0 i32)
    local.get 0
    ref.cast (ref $C1_Node)
    local.set 2
    local.get 2
    struct.get $C1_Node 2
    ref.cast (ref $Object)
    local.set 4
    local.get 1
    i32.const 1
    i32.add
    local.set 5
    local.get 4
    ref.as_non_null
    local.get 5
    call $dispatch_I0_Tree_sum
    local.get 2
    struct.get $C1_Node 3
    ref.cast (ref $Object)
    local.set 6
    local.get 1
    i32.const 1
    i32.add
    local.set 7
    local.get 6
    ref.as_non_null
    local.get 7
    call $dispatch_I0_Tree_sum
    i32.add
  )
  (func $dispatch_I0_Tree_sum (type $t1) (param $$recv (ref $Object)) (param $$a1 i32) (result i32)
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
        return_call $M0_fn3_sum
      end
      local.get 0
      local.get 1
      return_call $M0_fn5_sum
    end
    local.get 0
    local.get 1
    local.get 0
    struct.get $Object 0
    struct.get $VTable 4
    ref.as_non_null
    i32.const 0
    array.get $ITableArr
    ref.cast (ref $ITable_0_Tree)
    struct.get $ITable_0_Tree 0
    return_call_ref $t1
  )
  (func $C0_bm_sum (type $GenericCallSig) (param $self (ref $FnBase)) (param $args (ref $AnyArr)) (param $names (ref null $AnyArr)) (result (ref null $Any))
    (local $argLen i32)
    (local $optMask i32)
    (local $p0 (ref null $Any))
    (local $idx i32)
    (local $nameAny (ref null $Any))
    (local $valAny (ref null $Any))
    local.get 1
    array.len
    local.set 3
    global.get $G_MISSING
    local.set 5
    local.get 2
    ref.is_null
    if
      i32.const 0
      local.get 3
      i32.lt_s
      if
        local.get 1
        i32.const 0
        array.get $AnyArr
        local.set 5
      end
    else
      i32.const 0
      local.set 6
      loop
        local.get 6
        local.get 3
        i32.lt_s
        if
          local.get 1
          local.get 6
          array.get $AnyArr
          local.set 8
          local.get 2
          ref.as_non_null
          local.get 6
          array.get $AnyArr
          local.tee 7
          ref.is_null
          if
            local.get 6
            i32.const 0
            i32.eq
            if
              local.get 8
              local.set 5
            end
          else
            local.get 7
            ref.cast (ref $String)
            global.get $S_1
            ref.as_non_null
            call $str_eq
            if
              local.get 8
              local.set 5
            end
          end
          local.get 6
          i32.const 1
          i32.add
          local.set 6
          br 1
        end
      end
    end
    local.get 0
    ref.cast (ref $BoundMethod)
    struct.get $BoundMethod 3
    ref.cast (ref $C0_Leaf)
    local.get 5
    i32.const 5
    call $unbox_int
    call $M0_fn3_sum
    call $box_int
  )
  (func $C1_bm_sum (type $GenericCallSig) (param $self (ref $FnBase)) (param $args (ref $AnyArr)) (param $names (ref null $AnyArr)) (result (ref null $Any))
    (local $argLen i32)
    (local $optMask i32)
    (local $p0 (ref null $Any))
    (local $idx i32)
    (local $nameAny (ref null $Any))
    (local $valAny (ref null $Any))
    local.get 1
    array.len
    local.set 3
    global.get $G_MISSING
    local.set 5
    local.get 2
    ref.is_null
    if
      i32.const 0
      local.get 3
      i32.lt_s
      if
        local.get 1
        i32.const 0
        array.get $AnyArr
        local.set 5
      end
    else
      i32.const 0
      local.set 6
      loop
        local.get 6
        local.get 3
        i32.lt_s
        if
          local.get 1
          local.get 6
          array.get $AnyArr
          local.set 8
          local.get 2
          ref.as_non_null
          local.get 6
          array.get $AnyArr
          local.tee 7
          ref.is_null
          if
            local.get 6
            i32.const 0
            i32.eq
            if
              local.get 8
              local.set 5
            end
          else
            local.get 7
            ref.cast (ref $String)
            global.get $S_1
            ref.as_non_null
            call $str_eq
            if
              local.get 8
              local.set 5
            end
          end
          local.get 6
          i32.const 1
          i32.add
          local.set 6
          br 1
        end
      end
    end
    local.get 0
    ref.cast (ref $BoundMethod)
    struct.get $BoundMethod 3
    ref.cast (ref $C1_Node)
    local.get 5
    i32.const 8
    call $unbox_int
    call $M0_fn5_sum
    call $box_int
  )
```

```wat
;; wat -O2 fn=sum
(func $M0_fn3_sum (type $t1) (param $$thisObj (ref $Object)) (param $depth i32) (result i32)
    (local $$this (ref null $C0_Leaf))
    (local $v_$recurse (ref null $Any))
    local.get 0
    ref.cast (ref $C0_Leaf)
    local.set 2
    local.get 2
    struct.get $C0_Leaf 1
    local.get 1
    i32.mul
  )
  (func $M0_fn5_sum (type $t1) (param $$thisObj (ref $Object)) (param $depth i32) (result i32)
    (local $$this (ref null $C1_Node))
    (local $v_$recurse (ref null $Any))
    (local $v_$cse0 i32)
    (local $$stTmp i32)
    (local $$ifRecv (ref null $Object))
    (local $$ifArg0 i32)
    (local $$ifRecv (ref null $Object))
    (local $$ifArg0 i32)
    local.get 0
    ref.cast (ref $C1_Node)
    local.set 2
    local.get 1
    i32.const 1
    i32.add
    local.tee 4
    drop
    local.get 2
    struct.get $C1_Node 2
    ref.cast (ref $Object)
    local.set 6
    local.get 4
    local.set 7
    local.get 6
    ref.as_non_null
    local.get 7
    call $dispatch_I0_Tree_sum
    local.get 2
    struct.get $C1_Node 3
    ref.cast (ref $Object)
    local.set 8
    local.get 4
    local.set 9
    local.get 8
    ref.as_non_null
    local.get 9
    call $dispatch_I0_Tree_sum
    i32.add
  )
  (func $dispatch_I0_Tree_sum (type $t1) (param $$recv (ref $Object)) (param $$a1 i32) (result i32)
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
        return_call $M0_fn3_sum
      end
      local.get 0
      local.get 1
      return_call $M0_fn5_sum
    end
    local.get 0
    local.get 1
    local.get 0
    struct.get $Object 0
    struct.get $VTable 4
    ref.as_non_null
    i32.const 0
    array.get $ITableArr
    ref.cast (ref $ITable_0_Tree)
    struct.get $ITable_0_Tree 0
    return_call_ref $t1
  )
  (func $C0_bm_sum (type $GenericCallSig) (param $self (ref $FnBase)) (param $args (ref $AnyArr)) (param $names (ref null $AnyArr)) (result (ref null $Any))
    (local $argLen i32)
    (local $optMask i32)
    (local $p0 (ref null $Any))
    (local $idx i32)
    (local $nameAny (ref null $Any))
    (local $valAny (ref null $Any))
    local.get 1
    array.len
    local.set 3
    global.get $G_MISSING
    local.set 5
    local.get 2
    ref.is_null
    if
      i32.const 0
      local.get 3
      i32.lt_s
      if
        local.get 1
        i32.const 0
        array.get $AnyArr
        local.set 5
      end
    else
      i32.const 0
      local.set 6
      loop
        local.get 6
        local.get 3
        i32.lt_s
        if
          local.get 1
          local.get 6
          array.get $AnyArr
          local.set 8
          local.get 2
          ref.as_non_null
          local.get 6
          array.get $AnyArr
          local.tee 7
          ref.is_null
          if
            local.get 6
            i32.const 0
            i32.eq
            if
              local.get 8
              local.set 5
            end
          else
            local.get 7
            ref.cast (ref $String)
            global.get $S_1
            ref.as_non_null
            call $str_eq
            if
              local.get 8
              local.set 5
            end
          end
          local.get 6
          i32.const 1
          i32.add
          local.set 6
          br 1
        end
      end
    end
    local.get 0
    ref.cast (ref $BoundMethod)
    struct.get $BoundMethod 3
    ref.cast (ref $C0_Leaf)
    local.get 5
    i32.const 5
    call $unbox_int
    call $M0_fn3_sum
    call $box_int
  )
  (func $C1_bm_sum (type $GenericCallSig) (param $self (ref $FnBase)) (param $args (ref $AnyArr)) (param $names (ref null $AnyArr)) (result (ref null $Any))
    (local $argLen i32)
    (local $optMask i32)
    (local $p0 (ref null $Any))
    (local $idx i32)
    (local $nameAny (ref null $Any))
    (local $valAny (ref null $Any))
    local.get 1
    array.len
    local.set 3
    global.get $G_MISSING
    local.set 5
    local.get 2
    ref.is_null
    if
      i32.const 0
      local.get 3
      i32.lt_s
      if
        local.get 1
        i32.const 0
        array.get $AnyArr
        local.set 5
      end
    else
      i32.const 0
      local.set 6
      loop
        local.get 6
        local.get 3
        i32.lt_s
        if
          local.get 1
          local.get 6
          array.get $AnyArr
          local.set 8
          local.get 2
          ref.as_non_null
          local.get 6
          array.get $AnyArr
          local.tee 7
          ref.is_null
          if
            local.get 6
            i32.const 0
            i32.eq
            if
              local.get 8
              local.set 5
            end
          else
            local.get 7
            ref.cast (ref $String)
            global.get $S_1
            ref.as_non_null
            call $str_eq
            if
              local.get 8
              local.set 5
            end
          end
          local.get 6
          i32.const 1
          i32.add
          local.set 6
          br 1
        end
      end
    end
    local.get 0
    ref.cast (ref $BoundMethod)
    struct.get $BoundMethod 3
    ref.cast (ref $C1_Node)
    local.get 5
    i32.const 8
    call $unbox_int
    call $M0_fn5_sum
    call $box_int
  )
```
