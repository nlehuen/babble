# Slice Bounds-Check Elimination, Endian Array/Slice BCE, and HIR Effect Refinement

References: `BIP096-I2`, `BIP096-D9`, `BIP096-D10`, `HirIntrinsic`, `HirEffectRefinePass`, `HirConstClonePass`, `InterfaceUnboxSpecializer`, `HirLicmPass`.

```babble
# babble module=refined_lib.ba
export def safeSum = fn (a: array of int): int -> (
    def d = if a.size() > 0 then (1) else (2)
    100 // d
)
```

## ArrayOp primitive endian GET/SET prove inBounds and nothrow

```babble
# skip interpreter-lean: unsupported: array, slice, and module imports
def rwArray = fn (x: int): int -> (
    def buf = array of byte (16)
    buf.setI32LE(0, x)
    buf.setI64BE(8, long(x) + 1L)
    buf.getI32LE(0) + int.wrap(buf.getI64BE(8))
)
assert(rwArray(10) == 21)
```

```hir
;; hir -O0 fn=rwArray
fn rwArray (x:int) -> int {pure unique}
  (def buf (array-new SIZE 16:int))
  (array-op SET_I32_LE var(buf) 0:int var(x))
  (array-op SET_I64_BE var(buf) 8:int (+:long (proven-convert[long] var(x)) 1:long))
  (+:int (array-op GET_I32_LE var(buf) 0:int) (proven-convert[int] (array-op GET_I64_BE var(buf) 8:int)))
```

```hir
;; hir -O1 fn=rwArray
fn rwArray (x:int) -> int {pure unique}
  (def buf (array-new SIZE 16:int))
  (array-op SET_I32_LE var(buf) 0:int var(x))
  (array-op SET_I64_BE var(buf) 8:int (+:long (proven-convert[long] var(x)) 1:long))
  (+:int (array-op GET_I32_LE var(buf) 0:int) (proven-convert[int] (array-op GET_I64_BE var(buf) 8:int)))
```

```hir
;; hir -O2 fn=rwArray
fn rwArray (x:int) -> int {nothrow unique}
  (def buf (array-new SIZE 16:int))
  (array-op SET_I32_LE var(buf) 0:int var(x))
  (array-op SET_I64_BE var(buf) 8:int (+:long (proven-convert[long] var(x)) 1:long))
  (+:int (array-op GET_I32_LE var(buf) 0:int) (proven-convert[int] (array-op GET_I64_BE var(buf) 8:int)))
```

```wat
;; wat -O2 fn=rwArray
(func $M0_fn1_rwArray (type $t1) (param $x i32) (result i32)
  (local $$linSavedSp i32)
  (local $$linPtr_2 i32)
  (local $$linLen_2 i32)
  (local $$linRet i32)
  (local $$linBytes i32)
  (local $$lbOff0 i32)
  (local $$lbVal0 i32)
  (local $$lbAddr0 i32)
  (local $$lbOff1 i32)
  (local $$lbVal1 i64)
  (local $$lbAddr1 i32)
  (local $$lbOff2 i32)
  (local $$lbAddr2 i32)
  (local $$lbOff3 i32)
  (local $$lbAddr3 i32)
  global.get $g_sp
  local.set 1
  block (result exnref)
    try_table (catch_all_ref 0)
      i32.const 16
      i32.const 2
      call $arr_check_neg
      local.set 3
      local.get 3
      local.set 5
      local.get 5
      call $lin_scratch_push
      local.set 2
      local.get 5
      i32.const 0
      i32.gt_s
      if
        local.get 2
        i32.const 0
        local.get 5
        memory.fill
      end
      i32.const 0
      local.set 6
      local.get 0
      local.set 7
      local.get 2
      local.get 6
      i32.add
      local.set 8
      local.get 8
      local.get 7
      i32.store align=1
      i32.const 8
      local.set 9
      local.get 0
      i64.extend_i32_s
      i64.const 1
      i64.add
      local.set 10
      local.get 2
      local.get 9
      i32.add
      local.set 11
      local.get 11
      local.get 10
      i64.const 56
      i64.shr_u
      i32.wrap_i64
      i32.store8
      local.get 11
      local.get 10
      i64.const 48
      i64.shr_u
      i32.wrap_i64
      i32.store8 offset=1
      local.get 11
      local.get 10
      i64.const 40
      i64.shr_u
      i32.wrap_i64
      i32.store8 offset=2
      local.get 11
      local.get 10
      i64.const 32
      i64.shr_u
      i32.wrap_i64
      i32.store8 offset=3
      local.get 11
      local.get 10
      i64.const 24
      i64.shr_u
      i32.wrap_i64
      i32.store8 offset=4
      local.get 11
      local.get 10
      i64.const 16
      i64.shr_u
      i32.wrap_i64
      i32.store8 offset=5
      local.get 11
      local.get 10
      i64.const 8
      i64.shr_u
      i32.wrap_i64
      i32.store8 offset=6
      local.get 11
      local.get 10
      i32.wrap_i64
      i32.store8 offset=7
      i32.const 0
      local.set 12
      local.get 2
      local.get 12
      i32.add
      local.set 13
      local.get 13
      i32.load align=1
      i32.const 8
      local.set 14
      local.get 2
      local.get 14
      i32.add
      local.set 15
      local.get 15
      i32.load8_u
      i32.const 24
      i32.shl
      local.get 15
      i32.load8_u offset=1
      i32.const 16
      i32.shl
      i32.or
      local.get 15
      i32.load8_u offset=2
      i32.const 8
      i32.shl
      i32.or
      local.get 15
      i32.load8_u offset=3
      i32.or
      i64.extend_i32_u
      i64.const 32
      i64.shl
      local.get 15
      i32.load8_u offset=4
      i32.const 24
      i32.shl
      local.get 15
      i32.load8_u offset=5
      i32.const 16
      i32.shl
      i32.or
      local.get 15
      i32.load8_u offset=6
      i32.const 8
      i32.shl
      i32.or
      local.get 15
      i32.load8_u offset=7
      i32.or
      i64.extend_i32_u
      i64.or
      i32.wrap_i64
      i32.add
      local.set 4
    end
    local.get 2
    i32.const 1114368
    i32.ge_u
    if
      local.get 2
      call $lin_heap_free
    end
    local.get 1
    global.set $g_sp
    local.get 4
    return
  end
  local.get 2
  i32.const 1114368
  i32.ge_u
  if
    local.get 2
    call $lin_heap_free
  end
  local.get 1
  global.set $g_sp
  throw_ref
)
```

## SliceOp primitive SET and endian GET/SET prove inBounds and nothrow

```babble
# skip interpreter-lean: unsupported: array, slice, and module imports
def rwSlice = fn (s: mut slice of byte, x: int): int -> (
    if s.size() >= 8 then (
        s.set(0, byte(1))
        s.setI16LE(2, short.wrap(x))
        int(s.get(0)) + int(s.getI16LE(2))
    ) else (0)
)
def a = array of byte (16)
assert(rwSlice(a.sliceLenMut(0, 8), 10) == 11)
```

```hir
;; hir -O0 fn=rwSlice
fn rwSlice (s:obj, x:int) -> int {unique}
  (if (>=:bool (slice-op SIZE var(s)) 8:int)
    (block
      (slice-op SET var(s) 0:int (convert.checked[byte] 1:int))
      (slice-op SET_I16_LE var(s) 2:int (widen[int] (proven-convert[short] var(x))))
      (+:int (proven-convert[int] (slice-op GET var(s) 0:int)) (proven-convert[int] (slice-op GET_I16_LE var(s) 2:int))))
    (block 0:int))
```

```hir
;; hir -O1 fn=rwSlice
fn rwSlice (s:obj, x:int) -> int {unique}
  (if (>=:bool (slice-op SIZE var(s)) 8:int)
    (block
      (slice-op SET var(s) 0:int 1:byte)
      (slice-op SET_I16_LE var(s) 2:int (widen[int] (proven-convert[short] var(x))))
      (+:int (proven-convert[int] (slice-op GET var(s) 0:int)) (proven-convert[int] (slice-op GET_I16_LE var(s) 2:int))))
    0:int)
```

```hir
;; hir -O2 fn=rwSlice
fn rwSlice (s:obj, x:int) -> int {nothrow unique}
  (if (>=:bool (slice-op SIZE var(s)) 8:int)
    (block
      (slice-op SET var(s) 0:int 1:byte)
      (slice-op SET_I16_LE var(s) 2:int (widen[int] (proven-convert[short] var(x))))
      (+:int (proven-convert[int] (slice-op GET var(s) 0:int)) (slice-op GET_I16_LE var(s) 2:int)))
    0:int)
```

## SliceOp reads and refined callees hoist out of loops in HirLicmPass

```babble
# babble large="helper exceeds inline threshold so HirLicmPass hoists refined callee"
# skip interpreter-lean: unsupported: array, slice, and module imports
def safeRead = fn (a: array of int): int -> (
    var s = 0
    for i in 0..<a.size() do (s += a.get(i))
    if a.size() > 0 then (s + a.get(0)) else (0)
)
def loopHoist = fn (s: slice of int, a: array of int, n: int): int -> (
    var acc = 0
    if s.size() > 0 then (
        for _ in 0..<n do (
            acc += s.get(0) + safeRead(a)
        )
    )
    acc
)
def arr = (array of int).of(5, 6, 7)
assert(loopHoist(arr.asSlice(), arr, 3) == 84)
```

```hir
;; hir -O0 fn=loopHoist
fn loopHoist (s:obj, a:obj, n:int) -> int {nothrow unique}
  (def acc 0:int)
  (if (>:bool (slice-op SIZE var(s)) 0:int)
    (block
      (for-range _ ..< 0:int var(n)
        (block
          (set acc += (+:int (slice-op GET var(s) 0:int) (call-fn safeRead var(a))))))))
  var(acc)
```

```hir
;; hir -O1 fn=loopHoist
fn loopHoist (s:obj, a:obj, n:int) -> int {nothrow unique}
  (def acc 0:int)
  (if (>:bool (slice-op SIZE var(s#1)) 0:int)
    (block
      (def $licm0 (array-op SIZE var(a)))
      (def $licm1 (>:bool (array-op SIZE var(a)) 0:int))
      (for-range _ ..< 0:int var(n)
        (block
          (set acc +=
            (block
              (def $try0 (slice-op GET var(s#1) 0:int))
              (def $try1
                (block
                  (def s#2 0:int)
                  (for-range i ..< 0:int var($licm0)
                    (block
                      (set s#2 += (array-op GET var(a) var(i)))))
                  (if var($licm1) (+:int var(s#2) (array-op GET var(a) 0:int)) 0:int)))
              (+:int var($try0) var($try1))))))))
  var(acc)
```

```hir
;; hir -O2 fn=loopHoist
fn loopHoist (s:obj, a:obj, n:int) -> int {nothrow unique}
  (def acc 0:int)
  (if (>:bool (slice-op SIZE var(s#1)) 0:int)
    (block
      (def $licm0 (slice-op GET var(s#1) 0:int))
      (def $licm1 (array-op SIZE var(a)))
      (def $licm2 (array-op GET var(a) 0:int))
      (for-range _ ..< 0:int var(n)
        (block
          (set acc +=
            (block
              (def $try0 var($licm0))
              (def $try1
                (block
                  (def s#2 0:int)
                  (block
                    (for-range i ..< 0:int var($licm1)
                      (block
                        (set s#2 += (array-op GET var(a) var(i)))))
                    (if (>:bool var($licm1) 0:int) (+:int var(s#2) var($licm2)) 0:int))))
              (+:int var($try0) var($try1))))))))
  var(acc)
```

## Bottom-up SCC refines acyclic callees while cyclic SCC stays non-terminating

```babble
# babble large="mutual recursion cycle tests non-terminating cyclic SCC preservation"
# skip interpreter-lean: unsupported: array, slice, and module imports
def leaf = fn (a: array of int): int -> (
    def d = if a.size() > 0 then (1) else (2)
    100 // d
)
def Cyc = class () (
    def cycA = fn (n: int): int -> (if n <= 0 then (0) else (this.cycB(n - 1) + 1))
    def cycB = fn (n: int): int -> (if n <= 0 then (0) else (this.cycA(n - 1) + 1))
)
def caller = fn (a: array of int, n: int): int -> (
    def _ = leaf(a)
    def _ = Cyc().cycA(n)
    42
)
assert(caller((array of int).of(7), 3) == 42)
```

```hir
;; hir -O0 fn=caller
fn caller (a:obj, n:int) -> int {pure unique}
  (def _#1 (call-fn leaf var(a)))
  (def _#2 (call-method (direct-new Cyc).cycA var(n)))
  42:int
```

```hir
;; hir -O1 fn=caller
fn caller (a:obj, n:int) -> int {pure unique}
  (block
    (def d (if (>:bool (array-op SIZE var(a)) 0:int) 1:int 2:int))
    (//:int 100:int var(d)))
  (block
    (def $this (direct-new Cyc))
    (if (<=:bool var(n) 0:int) 0:int (+:int (call-method var($this).cycB (-:int var(n) 1:int)) 1:int)))
  42:int
```

```hir
;; hir -O2 fn=caller
fn caller (a:obj, n:int) -> int {pure unique}
  (block
    (def $this (direct-new Cyc))
    (if (<=:bool var(n) 0:int) 0:int (+:int (call-method var($this).cycB (-:int var(n) 1:int)) 1:int)))
  42:int
```

## Try.finallyNothrow refreshes after HIR bounds proof

```babble
# skip interpreter-lean: unsupported: array, slice, and module imports
def checkFin = fn (x: int): int -> (
    def a = (array of int).of(10, 20)
    var r = 0
    try (
        r = 100 // x
    ) finally (
        r += a.get(0)
    )
    r
)
assert(checkFin(5) == 30)
```

```hir
;; hir -O0,-O1 fn=checkFin
fn checkFin (x:int) -> int {pure unique}
  (def a (array-new OF 10:int 20:int))
  (def r 0:int)
  (try
    (block
      (set r (//:int 100:int var(x))))
    (finally
      (set r += (array-op GET var(a) 0:int))))
  var(r)
```

```hir
;; hir -O2 fn=checkFin
fn checkFin (x:int) -> int {pure unique}
  (def a (array-new OF 10:int 20:int))
  (def r 0:int)
  (try
    (block
      (set r (//:int 100:int var(x))))
    (finally
      (set r += (array-op GET var(a) 0:int))))
  var(r)
```

## Cross-module exported function gains refined nothrow across module boundary

```babble
# skip interpreter-lean: unsupported: array, slice, and module imports
def lib = import("refined_lib.ba")
def useLib = fn (a: array of int): int -> (
    def _ = lib.safeSum(a)
    99
)
assert(useLib((array of int).of(3, 4)) == 99)
```

```hir
;; hir -O0 fn=useLib
fn useLib (a:obj) -> int {pure unique}
  (def _ (call-fn refined_lib.ba#safeSum var(a)))
  99:int
```

```hir
;; hir -O1 fn=useLib
fn useLib (a:obj) -> int {pure unique}
  (block
    (def d (if (>:bool (array-op SIZE var(a)) 0:int) 1:int 2:int))
    (//:int 100:int var(d)))
  99:int
```

```hir
;; hir -O2 fn=useLib
fn useLib (a:obj) -> int {nothrow unique}
  99:int
```

## Borrowed lambda specialization clones and refines to nothrow at -O2

```babble
# babble large="HOF exceeds InlinePass threshold to test HirConstClonePass"
def applyLoop = fn (n: int, f: fn (int): int): int -> (
    var acc = 0
    for i in 0..<6 do (
        if i % 2 == 0 then (acc += f(n + i)) else (acc += f(n - i))
    )
    var bonus = 0
    for j in 0..<3 do (bonus += j)
    if acc > 100 then (acc + bonus) else (acc + bonus + 1)
)
def runSpec = fn (x: int): int -> (
    applyLoop(x, fn (v: int): int -> (v * 2))
)
assert(runSpec(5) == 58)
```

```hir
;; hir -O0,-O1 fn=runSpec
fn runSpec (x:int) -> int {nothrow unique}
  (call-fn applyLoop var(x) (fn-ref <anon#0>))
```

```hir
;; hir -O2 fn=runSpec
fn runSpec (x:int) -> int {nothrow unique}
  (call-fn applyLoop$cc1_fn3 var(x))
```

## Single-implementation interface devirtualizes to DirectThisMethod

```babble
# babble large="interface method body exceeds inline threshold to observe DirectThisMethod"
def Worker = interface (def work: fn (int): int)
def Impl = class () implements Worker (
    def work = fn (x: int): int -> (
        var s = x
        for i in 0..<4 do (s += i)
        if s > 10 then (s + 1) else (s + 2)
    )
)
def runW = fn (w: Worker, x: int): int -> (w.work(x))
assert(runW(Impl(), 4) == 12)
```

```hir
;; hir -O0 fn=runW
fn runW (w:obj, x:int) -> int {pure unique}
  (call-iface var(w).work var(x))
```

```hir
;; hir -O1 fn=runW
fn runW (w:obj, x:int) -> int {nothrow unique}
  (block
    (def s var(x))
    (for-range i ..< 0:int 4:int
      (block
        (set s += var(i))))
    (if (>:bool var(s) 10:int) (+:int var(s) 1:int) (+:int var(s) 2:int)))
```

```hir
;; hir -O2 fn=runW
fn runW (w:obj, x:int) -> int {nothrow unique}
  (block
    (def s var(x))
    (for-range i ..< 0:int 4:int
      (block
        (set s += var(i))))
    (if (>:bool var(s) 10:int) (+:int var(s) 1:int) (+:int var(s) 2:int)))
```
