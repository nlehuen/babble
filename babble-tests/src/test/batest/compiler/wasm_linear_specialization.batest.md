# WebAssembly Tier 2 & Tier 2b Linear-Memory Specialization (`BIP089`)

References: `BIP089-D11`, `BIP089-D12`, `BIP089-D13`.

```skip
interpreter-lean: unsupported: array LE ops and slices
```

## Borrowed linear byte arrays specialize callee and lower mismatch to SIMD (`BIP089-D11`)

```babble
def diffPos = fn (a: array of byte, b: array of byte, n: int, k: int): int -> (
    def m = a.slice(0..<n).mismatch(b.slice(0..<n))
    if k <= 1 then (m) else (m + recurse(a, b, n, k - 1))
)
def run = fn (n: int): int -> (
    def x = array of byte (n); def y = array of byte (n)
    x.fill(byte(7)); y.fill(byte(7)); y.at(n - 1) = byte(9)
    diffPos(x, y, n, 2)
)
assert(run(32) == 62)
```

```hir
;; hir -O0 fn=diffPos
fn diffPos (a:obj, b:obj, n:int, k:int) -> int {pure unique}
  (def m (slice-op MISMATCH (slice-op OF_RANGE var(a) 0:int var(n)) (slice-op OF_RANGE var(b) 0:int var(n))))
  (if (<=:bool var(k) 1:int) (block var(m)) (block (+:int var(m) (self-recurse diffPos var(a) var(b) var(n) (-:int var(k) 1:int)))))
```

```hir
;; hir -O1,-O2 fn=diffPos
fn diffPos (a:obj, b:obj, n:int, k:int) -> int {pure unique}
  (def m (slice-op MISMATCH (slice-op OF_RANGE var(a) 0:int var(n)) (slice-op OF_RANGE var(b) 0:int var(n))))
  (if (<=:bool var(k) 1:int) var(m) (+:int var(m) (self-recurse diffPos var(a) var(b) var(n) (-:int var(k) 1:int))))
```

```wat
;; wat -O2 fn=run
(func $M0_fn2_run (type $t1) (param $n i32) (result i32)
  (local $$linSavedSp i32)
  (local $$linPtr_8 i32)
  (local $$linLen_8 i32)
  (local $$linPtr_9 i32)
  (local $$linLen_9 i32)
  (local $$linRet i32)
  (local $$linBytes0 i32)
  (local $$linBytes1 i32)
  (local $$lfVal0 i32)
  (local $$lfZero0 i32)
  (local $$lfVal1 i32)
  (local $$lfZero1 i32)
  (local $v_$atIdx i32)
  (local $$lIdx i32)
  (local $$lVal i32)
  global.get $g_sp
  local.set 1
  block (result exnref)
    try_table (catch_all_ref 0)
      local.get 0
      i32.const 6
      call $arr_check_neg
      local.set 3
      local.get 3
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
      i32.const 6
      call $arr_check_neg
      local.set 5
      local.get 5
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
      i32.const 7
      local.set 9
      i32.const 0
      local.set 10
      local.get 3
      i32.const 0
      i32.gt_s
      if
        local.get 2
        local.get 10
        i32.add
        local.get 9
        local.get 3
        memory.fill
      end
      i32.const 7
      local.set 11
      i32.const 0
      local.set 12
      local.get 5
      i32.const 0
      i32.gt_s
      if
        local.get 4
        local.get 12
        i32.add
        local.get 11
        local.get 5
        memory.fill
      end
      local.get 0
      i32.const 1
      i32.sub
      local.set 13
      local.get 13
      local.set 14
      i32.const 9
      local.set 15
      local.get 14
      local.get 5
      i32.const 7
      call $arr_check_bounds
      local.get 4
      local.get 14
      i32.add
      local.get 15
      i32.store8
      local.get 2
      local.get 3
      local.get 4
      local.get 5
      local.get 0
      i32.const 2
      call $M0_fn1_diffPos__lin3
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
(func $_babble_run (type $EnvArgsCount) (result i32)
  (local $exnVal (ref null $Any))
  (local $exnLine i32)
  ref.null $String
  global.set $G_LAST_ERROR
  i32.const 0
  global.set $G_LAST_ERROR_SITE
  block (result i32)
    block (type $ExnCatchPair)
      try_table (catch $babble_exn 0)
        call $_start
      end
      i32.const 0
      br 1
    end
    local.set 1
    local.set 0
    local.get 1
    global.set $G_LAST_ERROR_SITE
    local.get 0
    call $format
    global.set $G_LAST_ERROR
    i32.const 1
  end
)
```

## Non-escaping local owner object lowers private array field to linear memory (`BIP089-D12`)

```babble
def Acc = class () (
    private var b: mut array of int = array of int (2)
    def fill = fn mut (n: int): int -> (
        if n > this.b.size() then (this.b = this.b.copyOf(n))
        for i in 0..<n do (this.b.at(i) = i * 3)
        if n > 1 then (this.b.get(n - 1)) else (this.fill(2))
    )
)
def go = fn (n: int): int -> (def a = Acc(); a.fill(n))
assert(go(8) == 21)
```

```hir
;; hir -O0,-O1,-O2 fn=go
fn go (n:int) -> int {pure unique}
  (def a (direct-new Acc))
  (call-method var(a).fill var(n))
```

```wat
;; wat -O2 fn=go
(func $M0_fn3_go (type $t1) (param $n i32) (result i32)
  (local $v_a (ref null $Any))
  (local $$linRet i32)
  (local $$mRecv (ref $C0_Acc))
  block (result exnref)
    try_table (catch_all_ref 0)
      call $C0_Acc$new__lin
      local.set 1
      local.get 1
      ref.cast (ref $C0_Acc)
      local.set 3
      local.get 3
      local.get 0
      call $M0_fn2_fill__own
      local.set 2
    end
    local.get 1
    ref.test (ref $C0_Acc)
    if
      local.get 1
      ref.cast (ref null $C0_Acc)
      call $C0_Acc$drop__lin
      ref.null $C0_Acc
      local.set 1
    end
    local.get 2
    return
  end
  local.get 1
  ref.test (ref $C0_Acc)
  if
    local.get 1
    ref.cast (ref null $C0_Acc)
    call $C0_Acc$drop__lin
    ref.null $C0_Acc
    local.set 1
  end
  throw_ref
)
```
