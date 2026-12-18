# WebAssembly 3.0 (WasmGC) lowering invariants

References: BIP025-I2, BIP025-I5, BIP025-D7, BIP025-D11, BIP025-D13, BIP024, BIP028-D5, BIP031

## Immutable WasmGC record fields (BIP025-D11)

```babble
def Vec3 = record (x: double, y: double, z: double) (
    def lenSq = fn (): double -> (this.x * this.x + this.y * this.y + this.z * this.z)
)
def v = Vec3(3.0, 4.0, 0.0)
assert(v.lenSq() == 25.0)
```

```hir
;; hir -O0,-O1 record=Vec3
record Vec3 (x:double, y:double, z:double)
  (def lenSq (fn-ref Vec3.lenSq))
  fn Vec3.lenSq () -> double {nothrow unique}
    (+:double (+:double (*:double (get-this-field x) (get-this-field x)) (*:double (get-this-field y) (get-this-field y))) (*:double (get-this-field z) (get-this-field z)))
```

```hir
;; hir -O2 fn=Vec3.lenSq
fn Vec3.lenSq () -> double {nothrow unique}
  (block
    (def $cse0 (get-this-field x))
    (def $cse1 (get-this-field y))
    (def $cse2 (get-this-field z))
    (+:double (+:double (*:double var($cse0) var($cse0)) (*:double var($cse1) var($cse1))) (*:double var($cse2) var($cse2))))
```

```wat
;; wat -O1 record=Vec3
(type $C0_Vec3 (sub final $Object (struct (field $vtable (ref $VTable)) (field $f_x f64) (field $f_y f64) (field $f_z f64))))
```

## Constant-stack self tail call lowers to return_call (BIP024)

```babble
def sumTail = fn (n: int, acc: long): long -> (
    if n <= 0 then (acc) else (recurse(n - 1, acc + n))
)
assert(sumTail(1000, 0L) == 500500L)
```

```hir
;; hir -O0 fn=sumTail
fn sumTail (n:int, acc:long) -> long {nothrow unique}
  (if (<=:bool var(n) 0:int) (block var(acc)) (block (tail-call sumTail (-:int var(n) 1:int) (+:long var(acc) (convert[long] var(n))))))
```

```hir
;; hir -O1 fn=sumTail
fn sumTail (n:int, acc:long) -> long {nothrow unique}
  (if (<=:bool var(n) 0:int) var(acc) (tail-call sumTail (-:int var(n) 1:int) (+:long var(acc) (convert[long] var(n)))))
```

```hir
;; hir -O2 fn=sumTail
fn sumTail (n:int, acc:long) -> long {nothrow unique}
  (if (<=:bool var(n) 0:int) var(acc) (tail-call sumTail (-:int var(n) 1:int) (+:long var(acc) (convert[long] var(n)))))
```

```wat
;; wat -O1 fn=sumTail
(func $M0_fn1_sumTail (type $t1) (param $n i32) (param $acc i64) (result i64)
  (local $v_$recurse (ref null $Any))
  local.get 0
  i32.const 0
  i32.le_s
  if (result i64)
    local.get 1
  else
    local.get 0
    i32.const 1
    i32.sub
    local.get 1
    local.get 0
    i64.extend_i32_s
    i64.add
    return_call $M0_fn1_sumTail
  end
)
```

## Closed-world intersection bitset check uses single i64.and + i64.eq (BIP025-D7)

```babble
# skip interpreter-lean: unsupported: 'is'
def A = interface (
    def a: fn (): int
)
def B = interface (
    def b: fn (): int
)
def Both = record (v: int) implements A, B (
    def a = fn (): int -> (this.v)
    def b = fn (): int -> (this.v * 2)
)
def OnlyA = record (v: int) implements A (
    def a = fn (): int -> (this.v)
)
def isBoth = fn (x: any): bool -> (x is A & B)
assert(isBoth(Both(5)))
assert(not isBoth(OnlyA(5)))
```

```hir
;; hir -O0,-O1 fn=isBoth
fn isBoth (x:obj) -> bool {nothrow unique}
  (is var(x) A&B)
```

```hir
;; hir -O2 fn=isBoth
fn isBoth (x:obj) -> bool {nothrow unique}
  (is var(x) A&B)
```

```wat
;; wat -O1 fn=isBoth
(func $M0_fn8_isBoth (type $t1) (param $x (ref null $Any)) (result i32)
  (local $v_$recurse (ref null $Any))
  (local $$isVal (ref null $Any))
  local.get 0
  local.set 2
  local.get 2
  ref.test (ref $Object)
  if (result i32)
    local.get 2
    ref.cast (ref $Object)
    struct.get $Object 0
    struct.get $VTable 2
    i64.const 3
    i64.and
    i64.const 3
    i64.eq
  else
    i32.const 0
  end
)
```

## Single-implementer interface devirtualization avoids ITable lookup (BIP025-D7)

```babble
def Sole = interface (
    def compute: fn (n: int): int
)
def OnlyImpl = record (base: int) implements Sole (
    def compute = fn (n: int): int -> (this.base + n)
)
def runSole = fn (s: Sole, k: int): int -> (s.compute(k))
assert(runSole(OnlyImpl(40), 2) == 42)
```

```hir
;; hir -O0,-O1 fn=runSole
fn runSole (s:obj, k:int) -> int {pure unique}
  (call-iface var(s).compute var(k))
```

```hir
;; hir -O2 fn=runSole
fn runSole (s:obj, k:int) -> int {pure unique}
  (call-iface var(s).compute var(k))
```

```wat
;; wat -O1 fn=runSole
(func $M0_fn4_runSole (type $t1) (param $s (ref null $Any)) (param $k i32) (result i32)
  (local $v_$recurse (ref null $Any))
  (local $$devRecv (ref null $C0_OnlyImpl))
  local.get 0
  ref.cast (ref $C0_OnlyImpl)
  local.set 3
  local.get 3
  ref.as_non_null
  local.get 1
  call $M0_fn3_compute
)
```

## Statement-position ifs and blocks materialize no value (BIP025-D7)

```babble
def pick = fn (a: double, b: double, c: double): double -> (
    var best: double = a
    var n: int = 0
    if b < best then (best = b; n = n + 1)
    if c < best then (best = c; n = n + 1) else (n = n - 1)
    best + n
)
assert(pick(3.0, 1.0, 2.0) == 1.0)
assert(pick(3.0, 2.0, 1.0) == 3.0)
```

```hir
;; hir -O0 fn=pick
fn pick (a:double, b:double, c:double) -> double {nothrow unique}
  (def best var(a))
  (def n 0:int)
  (if (<:bool var(b) var(best)) (box (block
        (set best var(b))
        (set n (+:int var(n) 1:int)))))
  (if (<:bool var(c) var(best))
    (block
      (set best var(c))
      (set n (+:int var(n) 1:int)))
    (block (set n (-:int var(n) 1:int))))
  (+:double var(best) (convert[double] var(n)))
```

```hir
;; hir -O1 fn=pick
fn pick (a:double, b:double, c:double) -> double {nothrow unique}
  (def best var(a))
  (def n 0:int)
  (if (<:bool var(b) var(best)) (box (block
        (set best var(b))
        (set n (+:int var(n) 1:int)))))
  (if (<:bool var(c) var(best))
    (block
      (set best var(c))
      (set n (+:int var(n) 1:int)))
    (set n (-:int var(n) 1:int)))
  (+:double var(best) (convert[double] var(n)))
```

```hir
;; hir -O2 fn=pick
fn pick (a:double, b:double, c:double) -> double {nothrow unique}
  (def best var(a))
  (def n 0:int)
  (if (<:bool var(b) var(a)) (box (block
        (set best var(b))
        (set n 1:int))))
  (if (<:bool var(c) var(best))
    (block
      (set best var(c))
      (set n (+:int var(n) 1:int)))
    (set n (-:int var(n) 1:int)))
  (+:double var(best) (convert[double] var(n)))
```

```wat
;; wat -O1 fn=pick
(func $M0_fn1_pick (type $t1) (param $a f64) (param $b f64) (param $c f64) (result f64)
  (local $v_best f64)
  (local $v_n i32)
  (local $v_$recurse (ref null $Any))
  (local $$stTmp0 f64)
  (local $$stTmp1 i32)
  (local $$stTmp2 f64)
  (local $$stTmp3 i32)
  (local $$stTmp4 f64)
  (local $$stTmp5 i32)
  (local $$stTmp6 i32)
  local.get 0
  local.tee 3
  drop
  i32.const 0
  local.tee 4
  drop
  local.get 1
  local.get 3
  f64.lt
  if
    local.get 1
    local.tee 3
    drop
    local.get 4
    i32.const 1
    i32.add
    local.tee 4
    drop
  end
  local.get 2
  local.get 3
  f64.lt
  if
    local.get 2
    local.tee 3
    drop
    local.get 4
    i32.const 1
    i32.add
    local.tee 4
    drop
  else
    local.get 4
    i32.const 1
    i32.sub
    local.tee 4
    drop
  end
  local.get 3
  local.get 4
  f64.convert_i32_s
  f64.add
)
```

```wat
;; wat -O2 fn=pick
(func $M0_fn1_pick (type $t1) (param $a f64) (param $b f64) (param $c f64) (result f64)
  (local $v_best f64)
  (local $v_n i32)
  (local $v_$recurse (ref null $Any))
  (local $$stTmp0 f64)
  (local $$stTmp1 i32)
  (local $$stTmp2 f64)
  (local $$stTmp3 i32)
  (local $$stTmp4 f64)
  (local $$stTmp5 i32)
  (local $$stTmp6 i32)
  local.get 0
  local.tee 3
  drop
  i32.const 0
  local.tee 4
  drop
  local.get 1
  local.get 0
  f64.lt
  if
    local.get 1
    local.tee 3
    drop
    i32.const 1
    local.tee 4
    drop
  end
  local.get 2
  local.get 3
  f64.lt
  if
    local.get 2
    local.tee 3
    drop
    local.get 4
    i32.const 1
    i32.add
    local.tee 4
    drop
  else
    local.get 4
    i32.const 1
    i32.sub
    local.tee 4
    drop
  end
  local.get 3
  local.get 4
  f64.convert_i32_s
  f64.add
)
```

## Nothrow finally elides inner suppression handler (BIP025-D13, BIP028-D5)

```babble
# skip verifier-lean: outside the fragment: typed catch
var cleanup = 0
def safeFinally = fn io (boom: bool): int -> (
    try (
        if boom then (throw exception("boom"))
        10
    ) finally (
        cleanup = cleanup + 1
    )
)
assert(safeFinally(false) == 10)
assert(cleanup == 1)
def caught = try (
    safeFinally(true)
    false
) catch _: exception (
    true
)
assert(caught)
assert(cleanup == 2)
```

```hir
;; hir -O0 fn=safeFinally
fn safeFinally (boom:bool) -> int {io}
  (try
    (block
      (if var(boom) (block (throw (jnew BabbleException "boom"))))
      10:int)
    (finally
      (set-name cleanup (+:int name(cleanup) 1:int))))
```

```hir
;; hir -O1 fn=safeFinally
fn safeFinally (boom:bool) -> int {io}
  (try
    (block
      (if var(boom) (throw (jnew BabbleException "boom")))
      10:int)
    (finally
      (set-name cleanup (+:int name(cleanup) 1:int))))
```

```hir
;; hir -O2 fn=safeFinally
fn safeFinally (boom:bool) -> int {io}
  (try
    (block
      (if var(boom) (throw (jnew BabbleException "boom")))
      10:int)
    (finally
      (set-name cleanup (+:int name(cleanup) 1:int))))
```

```wat
;; wat -O1 fn=safeFinally
(func $M0_fn1_safeFinally (type $t1) (param $boom i32) (result i32)
  (local $v_$recurse (ref null $Any))
  (local $$tryRes i32)
  (local $$exitKind i32)
  (local $$finRet i32)
  (local $$finBrk (ref null $Any))
  (local $$finExnVal (ref null $Any))
  (local $$finExnLine i32)
  (local $$finExnRef exnref)
  (local $$exMsg (ref null $String))
  (local $$exCause (ref null $Any))
  (local $$mTmp (ref null $Any))
  (local $$throwVal (ref null $Any))
  (local $$asgnTmp0 (ref null $Any))
  (local $$asgnTmp1 (ref null $Any))
  i32.const 0
  local.set 3
  block (result i32)
    block (type $ExnCatchRefTriple)
      block
        try_table (catch_ref $babble_exn 1)
          local.get 0
          if
            global.get $S_1
            ref.as_non_null
            local.tee 11
            ref.is_null
            if (result (ref null $String))
              ref.null $String
            else
              local.get 11
              call $format
            end
            local.set 9
            local.get 9
            local.get 10
            i32.const 4
            call $make_exn
            local.tee 12
            ref.is_null
            if
              global.get $S_2
              ref.as_non_null
              i32.const 1
              call $throw_msg
              unreachable
            end
            local.get 12
            ref.test (ref $BabbleException)
            i32.eqz
            if
              call $env_capture_stack
            end
            local.get 12
            ref.as_non_null
            i32.const 1
            throw $babble_exn
            drop
          end
          i32.const 10
          local.set 2
        end
      end
      global.get $M0_g_cleanup
      i32.const 7
      call $unbox_int
      i32.const 1
      i32.add
      call $box_int
      local.set 13
      global.get $M0_g_cleanup
      global.get $G_UNDEFINED
      ref.eq
      if
        global.get $S_3
        ref.as_non_null
        i32.const 7
        call $throw_msg
        unreachable
      end
      local.get 13
      global.set $M0_g_cleanup
      local.get 13
      drop
      local.get 3
      i32.const 1
      i32.eq
      if
        local.get 4
        return
      end
      local.get 2
      br 1
    end
    local.set 8
    local.set 7
    local.set 6
    global.get $M0_g_cleanup
    i32.const 7
    call $unbox_int
    i32.const 1
    i32.add
    call $box_int
    local.set 14
    global.get $M0_g_cleanup
    global.get $G_UNDEFINED
    ref.eq
    if
      global.get $S_3
      ref.as_non_null
      i32.const 7
      call $throw_msg
      unreachable
    end
    local.get 14
    global.set $M0_g_cleanup
    local.get 14
    drop
    local.get 8
    ref.as_non_null
    throw_ref
  end
)
```

## Power-of-two mod and floorDiv lower to bitmask and shift (BIP031)

```babble
def pow2DivMod = fn (x: int): int -> ( (x // 8) + (x % 8) )
assert(pow2DivMod(-7) == 0 and pow2DivMod(19) == 5)
```

```hir
;; hir -O0 fn=pow2DivMod
fn pow2DivMod (x:int) -> int {nothrow unique}
  (+:int (//:int var(x) 8:int) (%:int var(x) 8:int))
```

```hir
;; hir -O1 fn=pow2DivMod
fn pow2DivMod (x:int) -> int {nothrow unique}
  (+:int (//:int var(x) 8:int) (%:int var(x) 8:int))
```

```hir
;; hir -O2 fn=pow2DivMod
fn pow2DivMod (x:int) -> int {nothrow unique}
  (+:int (//:int var(x) 8:int) (%:int var(x) 8:int))
```

```wat
;; wat -O1 fn=pow2DivMod
(func $M0_fn1_pow2DivMod (type $t1) (param $x i32) (result i32)
  (local $v_$recurse (ref null $Any))
  local.get 0
  i32.const 3
  i32.shr_s
  local.get 0
  i32.const 7
  i32.and
  i32.add
)
```

## Counted range loop lowers to unboxed Wasm loop without range allocation (BIP031)

```babble
def sumCounted = fn (n: int): int -> (
    var acc = 0
    for i in 0..<n do ( acc += i )
    acc
)
assert(sumCounted(6) == 15 and sumCounted(0) == 0)
```

```hir
;; hir -O0 fn=sumCounted
fn sumCounted (n:int) -> int {nothrow unique}
  (def acc 0:int)
  (for-range i ..< 0:int var(n)
    (block
      (set acc += var(i))))
  var(acc)
```

```hir
;; hir -O1 fn=sumCounted
fn sumCounted (n:int) -> int {nothrow unique}
  (def acc 0:int)
  (for-range i ..< 0:int var(n)
    (block
      (set acc += var(i))))
  var(acc)
```

```hir
;; hir -O2 fn=sumCounted
fn sumCounted (n:int) -> int {nothrow unique}
  (def acc 0:int)
  (for-range i ..< 0:int var(n)
    (block
      (set acc += var(i))))
  var(acc)
```

```wat
;; wat -O1 fn=sumCounted
(func $M0_fn1_sumCounted (type $t1) (param $n i32) (result i32)
  (local $v_acc i32)
  (local $v_$recurse (ref null $Any))
  (local $$stTmp0 i32)
  (local $$rStart i32)
  (local $$rEnd i32)
  (local $$rLast i32)
  (local $$rIdx i32)
  (local $v_i i32)
  (local $$stTmp1 i32)
  (local $$stTmp2 i32)
  i32.const 0
  local.tee 1
  drop
  i32.const 0
  local.set 4
  local.get 0
  local.set 5
  block
    local.get 4
    local.get 5
    i32.lt_s
    if
      local.get 5
      i32.const 1
      i32.sub
      local.set 6
      local.get 4
      local.set 7
      loop
        block
          local.get 7
          local.tee 8
          drop
          local.get 1
          local.get 8
          i32.add
          local.tee 1
          drop
        end
        local.get 7
        local.get 6
        i32.ne
        if
          local.get 7
          i32.const 1
          i32.add
          local.set 7
          br 1
        end
      end
    end
  end
  local.get 1
)
```

## A loop whose value is used keeps its result local (BIP071-D1)

A statement-position loop materializes no value, but `lastOver` returns its `while`: the value of
`break i`, or the body's last value when the loop ends on its condition.

```babble
def lastOver = fn (n: int): int? -> (
    var i = 0
    while i < n do (
        i += 1
        if i * i > n then (break i)
    )
)
assert(lastOver(10) == 4)
assert(lastOver(0) == null)
```

```hir
;; hir -O0 fn=lastOver
fn lastOver (n:int) -> obj {nothrow unique}
  (def i 0:int)
  (while (<:bool var(i) var(n))
    (block
      (set i += 1:int)
      (if (>:bool (*:int var(i) var(i)) var(n)) (block (break var(i))))))
```

```hir
;; hir -O1 fn=lastOver
fn lastOver (n:int) -> obj {nothrow unique}
  (def i 0:int)
  (while (<:bool var(i) var(n))
    (block
      (set i += 1:int)
      (if (>:bool (*:int var(i) var(i)) var(n)) (break var(i)))))
```

```hir
;; hir -O2 fn=lastOver
fn lastOver (n:int) -> obj {nothrow unique}
  (def i 0:int)
  (while (<:bool var(i) var(n))
    (block
      (set i += 1:int)
      (if (>:bool (*:int var(i) var(i)) var(n)) (break var(i)))))
```

```wat
;; wat -O1 fn=lastOver
(func $M0_fn1_lastOver (type $t1) (param $n i32) (result (ref null $Any))
  (local $v_i i32)
  (local $v_$recurse (ref null $Any))
  (local $$stTmp0 i32)
  (local $$whileRes (ref null $Any))
  (local $$stTmp1 i32)
  i32.const 0
  local.tee 1
  drop
  ref.null $Any
  local.set 4
  block (result (ref null $Any))
    loop
      local.get 1
      local.get 0
      i32.lt_s
      if
        local.get 1
        i32.const 1
        i32.add
        local.tee 1
        drop
        local.get 1
        local.get 1
        i32.mul
        local.get 0
        i32.gt_s
        if (result (ref null $Any))
          local.get 1
          call $box_int
          br 3
        else
          ref.null $Any
        end
        local.set 4
        br 1
      end
    end
    local.get 4
  end
)
```
