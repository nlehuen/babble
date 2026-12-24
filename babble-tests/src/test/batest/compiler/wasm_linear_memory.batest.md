# WebAssembly Hybrid Linear Memory & Shadow-Stack Lowering (`BIP089`)

References: `BIP089-D5`, `BIP089-D8`.

```skip
interpreter-lean: unsupported: array LE ops and slices
```

## Non-escaping local byte array lowers to shadow-stack linear memory at `-O2` (`BIP089-D8`)

```babble
def pack = fn (x: int, y: long): long -> (
    def buf = array of byte (32)
    buf.setI32LE(0, x)
    buf.setI64LE(4, y)
    long(buf.getI32LE(0)) + buf.getI64LE(4)
)
assert(pack(10, 200L) == 210L)
```

```hir
;; hir -O0,-O1,-O2 fn=pack
fn pack (x:int, y:long) -> long {pure unique}
  (def buf (array-new SIZE 32:int))
  (array-op SET_I32_LE var(buf) 0:int var(x))
  (array-op SET_I64_LE var(buf) 4:int var(y))
  (+:long (proven-convert[long] (array-op GET_I32_LE var(buf) 0:int)) (array-op GET_I64_LE var(buf) 4:int))
```

```wat
;; wat -O2 fn=pack
(func $M0_fn1_pack (type $t1) (param $x i32) (param $y i64) (result i64)
  (local $$linSavedSp i32)
  (local $$linPtr_3 i32)
  (local $$linLen_3 i32)
  (local $$linRet i64)
  (local $$linBytes i32)
  (local $$lbOff0 i32)
  (local $$lbVal0 i32)
  (local $$lbK0 i32)
  (local $$lbAddr0 i32)
  (local $$lbOff1 i32)
  (local $$lbVal1 i64)
  (local $$lbK1 i32)
  (local $$lbAddr1 i32)
  (local $$lbOff2 i32)
  (local $$lbAddr2 i32)
  (local $$lbOff3 i32)
  (local $$lbAddr3 i32)
  global.get $g_sp
  local.set 2
  block (result exnref)
    try_table (catch_all_ref 0)
      i32.const 32
      i32.const 2
      call $arr_check_neg
      local.set 4
      local.get 4
      local.set 6
      local.get 6
      call $lin_scratch_push
      local.set 3
      local.get 6
      i32.const 0
      i32.gt_s
      if
        local.get 3
        i32.const 0
        local.get 6
        memory.fill
      end
      i32.const 0
      local.set 7
      local.get 0
      local.set 8
      local.get 7
      i32.const 0
      i32.lt_s
      local.get 7
      local.get 4
      i32.const 4
      i32.sub
      i32.gt_s
      i32.or
      if
        local.get 7
        i32.const 0
        i32.ge_s
        if
          i32.const 0
          local.set 9
          block
            loop
              local.get 9
              i32.const 4
              i32.ge_s
              br_if 1
              local.get 7
              local.get 9
              i32.add
              local.get 4
              i32.ge_s
              br_if 1
              local.get 3
              local.get 7
              local.get 9
              i32.add
              i32.add
              local.get 8
              local.get 9
              i32.const 3
              i32.shl
              i32.shr_u
              i32.store8
              local.get 9
              i32.const 1
              i32.add
              local.set 9
              br 0
            end
          end
        end
        global.get $S_1
        ref.as_non_null
        i32.const 3
        call $throw_msg
        unreachable
      end
      local.get 3
      local.get 7
      i32.add
      local.set 10
      local.get 10
      local.get 8
      i32.store align=1
      i32.const 4
      local.set 11
      local.get 1
      local.set 12
      local.get 11
      i32.const 0
      i32.lt_s
      local.get 11
      local.get 4
      i32.const 8
      i32.sub
      i32.gt_s
      i32.or
      if
        local.get 11
        i32.const 0
        i32.ge_s
        if
          i32.const 0
          local.set 13
          block
            loop
              local.get 13
              i32.const 8
              i32.ge_s
              br_if 1
              local.get 11
              local.get 13
              i32.add
              local.get 4
              i32.ge_s
              br_if 1
              local.get 3
              local.get 11
              local.get 13
              i32.add
              i32.add
              local.get 12
              local.get 13
              i32.const 3
              i32.shl
              i64.extend_i32_u
              i64.shr_u
              i32.wrap_i64
              i32.store8
              local.get 13
              i32.const 1
              i32.add
              local.set 13
              br 0
            end
          end
        end
        global.get $S_1
        ref.as_non_null
        i32.const 4
        call $throw_msg
        unreachable
      end
      local.get 3
      local.get 11
      i32.add
      local.set 14
      local.get 14
      local.get 12
      i64.store align=1
      i32.const 0
      local.set 15
      local.get 15
      i32.const 0
      i32.lt_s
      local.get 15
      local.get 4
      i32.const 4
      i32.sub
      i32.gt_s
      i32.or
      if
        global.get $S_1
        ref.as_non_null
        i32.const 5
        call $throw_msg
        unreachable
      end
      local.get 3
      local.get 15
      i32.add
      local.set 16
      local.get 16
      i32.load align=1
      i64.extend_i32_s
      i32.const 4
      local.set 17
      local.get 17
      i32.const 0
      i32.lt_s
      local.get 17
      local.get 4
      i32.const 8
      i32.sub
      i32.gt_s
      i32.or
      if
        global.get $S_1
        ref.as_non_null
        i32.const 5
        call $throw_msg
        unreachable
      end
      local.get 3
      local.get 17
      i32.add
      local.set 18
      local.get 18
      i64.load align=1
      i64.add
      local.set 5
    end
    local.get 3
    i32.const 1114368
    i32.ge_u
    if
      local.get 3
      call $lin_heap_free
    end
    local.get 2
    global.set $g_sp
    local.get 5
    return
  end
  local.get 3
  i32.const 1114368
  i32.ge_u
  if
    local.get 3
    call $lin_heap_free
  end
  local.get 2
  global.set $g_sp
  throw_ref
)
```

## Non-escaping float arrays with scalarized slice dot lower zero-copy to `lin_simd_dot_f32` (`BIP089-D8`)

```babble
def linDot = fn (n: int): float -> (
    def a = array of float (n)
    def b = array of float (n)
    for i in 0..<n do (a.at(i) = float(i); b.at(i) = 1.0f)
    a.slice(0, n).dot(b.slice(0, n))
)
assert(linDot(16) == 120.0f)
```

```hir
;; hir -O0 fn=linDot
fn linDot (n:int) -> float {pure unique}
  (def a (array-new SIZE var(n)))
  (def b (array-new SIZE var(n)))
  (for-range i ..< 0:int var(n)
    (block
      (block
        (def $atRecv#1 var(a))
        (def $atIdx#1 var(i))
        (def $atVal#1 (proven-convert[float] var(i)))
        (array-op SET var($atRecv#1) var($atIdx#1) var($atVal#1))
        var($atVal#1))
      (block
        (def $atRecv#2 var(b))
        (def $atIdx#2 var(i))
        (def $atVal#2 1.0:float)
        (array-op SET var($atRecv#2) var($atIdx#2) var($atVal#2))
        var($atVal#2))))
  (slice-op DOT (slice-op OF_RANGE var(a) 0:int var(n)) (slice-op OF_RANGE var(b) 0:int var(n)))
```

```hir
;; hir -O1 fn=linDot
fn linDot (n:int) -> float {pure unique}
  (def a (array-new SIZE var(n)))
  (def b (array-new SIZE var(n)))
  (for-range i ..< 0:int var(n)
    (block
      (block
        (def $atRecv#1 var(a))
        (def $atIdx#1 var(i))
        (def $atVal (proven-convert[float] var(i)))
        (array-op SET var($atRecv#1) var($atIdx#1) var($atVal))
        var($atVal))
      (block
        (def $atRecv#2 var(b))
        (def $atIdx#2 var(i))
        (array-op SET var($atRecv#2) var($atIdx#2) 1.0:float)
        1.0:float)))
  (block
    (def $sl_r$base var(a))
    (def $sl_end#1 var(n))
    (def $sl_arrLen#1 (array-op SIZE var($sl_r$base)))
    (if (or (<:bool var($sl_end#1) 0:int) (>:bool var($sl_end#1) var($sl_arrLen#1)))
      (block
        (array-op GET var($sl_r$base) -1:int)
        null)
      null)
    (def $sl_r$len var($sl_end#1))
    (def $sl_o$base var(b))
    (def $sl_end#2 var(n))
    (def $sl_arrLen#2 (array-op SIZE var($sl_o$base)))
    (if (or (<:bool var($sl_end#2) 0:int) (>:bool var($sl_end#2) var($sl_arrLen#2)))
      (block
        (array-op GET var($sl_o$base) -1:int)
        null)
      null)
    (def $sl_o$len var($sl_end#2))
    (slice-op DOT_RAW var($sl_r$base) 0:int var($sl_r$len) var($sl_o$base) 0:int var($sl_o$len)))
```

```hir
;; hir -O2 fn=linDot
fn linDot (n:int) -> float {pure unique}
  (def a (array-new SIZE var(n)))
  (def b (array-new SIZE var(n)))
  (for-range i ..< 0:int var(n)
    (block
      (block
        (def $atVal (proven-convert[float] var(i)))
        (array-op SET var(a) var(i) var($atVal))
        var($atVal))
      (block
        (array-op SET var(b) var(i) 1.0:float)
        1.0:float)))
  (block
    (def $sl_arrLen#1 (array-op SIZE var(a)))
    (if (>:bool var(n) var($sl_arrLen#1))
      (block
        (array-op GET var(a) -1:int)
        null)
      null)
    (def $sl_arrLen#2 (array-op SIZE var(b)))
    (if (>:bool var(n) var($sl_arrLen#2))
      (block
        (array-op GET var(b) -1:int)
        null)
      null)
    (slice-op DOT_RAW var(a) 0:int var(n) var(b) 0:int var(n)))
```

```wat
;; wat -O2 fn=linDot
(func $M0_fn1_linDot (type $t1) (param $n i32) (result f32)
  (local $$linSavedSp i32)
  (local $$linPtr_2 i32)
  (local $$linLen_2 i32)
  (local $$linPtr_3 i32)
  (local $$linLen_3 i32)
  (local $$linRet f32)
  (local $$linBytes0 i32)
  (local $$linBytes1 i32)
  (local $$rStart i32)
  (local $$rEnd i32)
  (local $$rLast i32)
  (local $$rIdx i32)
  (local $v_i i32)
  (local $v_$atVal f32)
  (local $$lIdx0 i32)
  (local $$lVal0 f32)
  (local $$lIdx1 i32)
  (local $$lVal1 f32)
  (local $v_$sl_arrLen0 i32)
  (local $v_$sl_arrLen1 i32)
  (local $$lIdx2 i32)
  (local $$lIdx3 i32)
  (local $$ldOffA i32)
  (local $$ldLenA i32)
  (local $$ldOffB i32)
  (local $$ldLenB i32)
  global.get $g_sp
  local.set 1
  block (result exnref)
    try_table (catch_all_ref 0)
      local.get 0
      i32.const 2
      call $arr_check_neg
      local.set 3
      local.get 3
      i32.const 536854528
      i32.gt_u
      if
        global.get $S_1
        ref.as_non_null
        i32.const 2
        call $throw_msg
        unreachable
      end
      local.get 3
      i32.const 2
      i32.shl
      local.set 7
      local.get 7
      call $lin_scratch_push
      local.set 2
      local.get 7
      i32.const 0
      i32.gt_s
      if
        local.get 2
        i32.const 0
        local.get 7
        memory.fill
      end
      local.get 0
      i32.const 3
      call $arr_check_neg
      local.set 5
      local.get 5
      i32.const 536854528
      i32.gt_u
      if
        global.get $S_1
        ref.as_non_null
        i32.const 3
        call $throw_msg
        unreachable
      end
      local.get 5
      i32.const 2
      i32.shl
      local.set 8
      local.get 8
      call $lin_scratch_push
      local.set 4
      local.get 8
      i32.const 0
      i32.gt_s
      if
        local.get 4
        i32.const 0
        local.get 8
        memory.fill
      end
      i32.const 0
      local.set 9
      local.get 0
      local.set 10
      block
        local.get 9
        local.get 10
        i32.lt_s
        if
          local.get 10
          i32.const 1
          i32.sub
          local.set 11
          local.get 9
          local.set 12
          loop
            block
              local.get 12
              local.set 13
              local.get 13
              f32.convert_i32_s
              local.set 14
              local.get 13
              local.set 15
              local.get 14
              local.set 16
              local.get 15
              local.get 3
              i32.const 4
              call $arr_check_bounds
              local.get 2
              local.get 15
              i32.const 2
              i32.shl
              i32.add
              local.get 16
              f32.store
              local.get 13
              local.set 17
              f32.const 1.0
              local.set 18
              local.get 17
              local.get 5
              i32.const 4
              call $arr_check_bounds
              local.get 4
              local.get 17
              i32.const 2
              i32.shl
              i32.add
              local.get 18
              f32.store
            end
            local.get 12
            local.get 11
            i32.ne
            if
              local.get 12
              i32.const 1
              i32.add
              local.set 12
              br 1
            end
          end
        end
      end
      local.get 3
      local.set 19
      local.get 0
      local.get 19
      i32.gt_s
      if
        i32.const -1
        local.set 21
        local.get 21
        local.get 3
        i32.const 5
        call $arr_check_bounds
        local.get 2
        local.get 21
        i32.const 2
        i32.shl
        i32.add
        f32.load
        drop
      else
      end
      local.get 5
      local.set 20
      local.get 0
      local.get 20
      i32.gt_s
      if
        i32.const -1
        local.set 22
        local.get 22
        local.get 5
        i32.const 5
        call $arr_check_bounds
        local.get 4
        local.get 22
        i32.const 2
        i32.shl
        i32.add
        f32.load
        drop
      else
      end
      i32.const 0
      local.set 23
      local.get 0
      local.set 24
      i32.const 0
      local.set 25
      local.get 0
      local.set 26
      local.get 24
      local.get 26
      i32.ne
      if
        global.get $S_2
        ref.as_non_null
        i32.const 5
        call $throw_msg
        unreachable
      end
      local.get 2
      local.get 23
      i32.const 2
      i32.shl
      i32.add
      local.get 4
      local.get 25
      i32.const 2
      i32.shl
      i32.add
      local.get 24
      call $lin_simd_dot_f32
      local.set 6
    end
    local.get 2
    i32.const 1114368
    i32.ge_u
    if
      local.get 2
      call $lin_heap_free
    end
    local.get 4
    i32.const 1114368
    i32.ge_u
    if
      local.get 4
      call $lin_heap_free
    end
    local.get 1
    global.set $g_sp
    local.get 6
    return
  end
  local.get 2
  i32.const 1114368
  i32.ge_u
  if
    local.get 2
    call $lin_heap_free
  end
  local.get 4
  i32.const 1114368
  i32.ge_u
  if
    local.get 4
    call $lin_heap_free
  end
  local.get 1
  global.set $g_sp
  throw_ref
)
```
