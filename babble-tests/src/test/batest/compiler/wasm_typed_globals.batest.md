# WebAssembly 3.0 typed module globals and definite-init guards

References: BIP071-D14, BIP071-I5

Module-level `def` and `var` bindings take their static WebAssembly value types (`i32`, `i64`, `f32`, `f64`, or `(ref null $T)`) directly on `$M<m>_g_<name>`, with no duplicate `_gp_` globals, no `$box_*`/`$unbox_*` round-trips, and an `$M<m>_gd_<name>` initialization flag only when execution order can observe the binding before its definition finishes.

## Unboxed primitive module vars update in place without boxing or TDZ guards

```babble
var count = 10
var total: double = 1.5
def step = fn io (d: int): double -> (
    count += d
    total += count
    total
)
assert(step(5) == 16.5 and step(2) == 33.5 and count == 17)
```

```hir
;; hir -O0,-O1,-O2 fn=step
fn step (d:int) -> double {io}
  (set-name count += var(d))
  (set-name total += name(count))
  name(total)
```

```wat
;; wat -O1,-O2 module
(module
  (type $t1 (func (result (ref null $Any))))
  (type $t2 (func (param i32) (result f64)))
  (type $t3 (func (param i32) (result i32)))
  (type $t4 (func (result externref)))
  (global $M0_state (mut i32) (i32.const 0))
  (global $M0_mod (mut (ref null $ModuleVal)) (ref.null $ModuleVal))
  (global $M0_g_count (mut i32) (i32.const 0))
  (global $M0_g_total (mut f64) (f64.const 0.0))
  (global $M0_g_step (mut (ref null $Any)) (ref.null $Any))
  (global $G_M0_fn1_step (mut (ref null $FnBase)) (ref.null $FnBase))
  (global $S_1 (mut (ref null $String)) (ref.null $String))
  (global $S_2 (mut (ref null $String)) (ref.null $String))
  (global $S_3 (mut (ref null $String)) (ref.null $String))
  (global $S_4 (mut (ref null $String)) (ref.null $String))
  (export "_start" (func $_start))
  (export "_babble_run" (func $_babble_run))
  (export "_babble_error_site" (func $_babble_error_site))
  (export "_babble_result_len" (func $_babble_result_len))
  (export "_babble_result_char" (func $_babble_result_char))
  (export "_babble_error_len" (func $_babble_error_len))
  (export "_babble_error_char" (func $_babble_error_char))
  (export "_babble_result_js" (func $_babble_result_js))
  (export "_babble_error_js" (func $_babble_error_js))
  (func $M0_init (result (ref null $Any)))
  (func $M0_fn1_step (param $d i32) (result f64))
  (func $M0_fn1_step$generic (param $self (ref $FnBase)) (param $args (ref $AnyArr)) (param $names (ref null $AnyArr)) (result (ref null $Any)))
  (func $_start)
  (func $_babble_run (result i32))
  (func $_babble_error_site (result i32))
  (func $_babble_result_len (result i32))
  (func $_babble_result_char (param $i i32) (result i32))
  (func $_babble_error_len (result i32))
  (func $_babble_error_char (param $i i32) (result i32))
  (func $_babble_result_js (result externref))
  (func $_babble_error_js (result externref))
)
```

```wat
;; wat -O1,-O2 fn=step
(func $M0_fn1_step (type $t1) (param $d i32) (result f64)
  global.get $M0_g_count
  local.get 0
  i32.add
  global.set $M0_g_count
  global.get $M0_g_total
  global.get $M0_g_count
  f64.convert_i32_s
  f64.add
  global.set $M0_g_total
  global.get $M0_g_total
)
```

## Unboxed flagset module vars support bitwise updates without allocation

```babble
# skip interpreter-lean: unsupported: 'flagset'
def Perm = enum ( def READ; def WRITE; def EXEC )
var perms: flagset of Perm = flagset(Perm.READ)
def grant = fn io (p: Perm): bool -> (
    perms |= p
    Perm.WRITE in perms and Perm.EXEC not in perms
)
assert(grant(Perm.WRITE) and perms.size() == 2)
```

```hir
;; hir -O0 fn=grant
fn grant (p:obj) -> bool {io}
  (set-name perms |= (box-flagset[Perm] (flagset-op.enum_bit Perm var(p))))
  (and (!=:bool (&:int (flagset-op.enum_bit Perm (enum-const Perm.WRITE#1)) name(perms)) 0:int) (==:bool (&:int (flagset-op.enum_bit Perm (enum-const Perm.EXEC#2)) name(perms)) 0:int))
```

```hir
;; hir -O1 fn=grant
fn grant (p:obj) -> bool {io}
  (set-name perms |= (box-flagset[Perm] (flagset-op.enum_bit Perm var(p))))
  (and (!=:bool (&:int 2:int name(perms)) 0:int) (==:bool (&:int 4:int name(perms)) 0:int))
```

```hir
;; hir -O2 fn=grant
fn grant (p:obj) -> bool {io}
  (set-name perms |= (box-flagset[Perm] (flagset-op.enum_bit Perm var(p))))
  (block
    (def $cse0 name(perms))
    (and (!=:bool (&:int 2:int var($cse0)) 0:int) (==:bool (&:int 4:int var($cse0)) 0:int)))
```

```wat
;; wat -O1 fn=grant
(func $M0_fn2_grant (type $t1) (param $p (ref null $C0_Perm)) (result i32)
  (local $$fsOrd i32)
  global.get $M0_g_perms
  local.get 0
  struct.get $C0_Perm 2
  local.set 1
  i32.const 1
  local.get 1
  i32.shl
  i32.or
  global.set $M0_g_perms
  i32.const 2
  global.get $M0_g_perms
  i32.and
  i32.const 0
  i32.ne
  if (result i32)
    i32.const 4
    global.get $M0_g_perms
    i32.and
    i32.const 0
    i32.eq
  else
    i32.const 0
  end
)
```

```wat
;; wat -O2 fn=grant
(func $M0_fn2_grant (type $t1) (param $p (ref null $C0_Perm)) (result i32)
  (local $$fsOrd i32)
  (local $v_$cse0 i32)
  global.get $M0_g_perms
  local.get 0
  struct.get $C0_Perm 2
  local.set 1
  i32.const 1
  local.get 1
  i32.shl
  i32.or
  global.set $M0_g_perms
  global.get $M0_g_perms
  local.set 2
  i32.const 2
  local.get 2
  i32.and
  i32.const 0
  i32.ne
  if (result i32)
    i32.const 4
    local.get 2
    i32.and
    i32.const 0
    i32.eq
  else
    i32.const 0
  end
)
```

## Typed reference module vars narrow classes and interfaces

```babble
# skip interpreter-lean: unsupported: non-null assertion '!'
def Metric = interface ( def score: fn (): int )
def Tag = record (label: string, n: int) implements Metric (
    def score = fn (): int -> (this.n)
)
var curTag: Tag? = Tag("a", 3)
var curMetric: Metric = Tag("b", 4)
def evalTag = fn io (): int -> (
    curTag = Tag("c", 7)
    curMetric = curTag!
    curMetric.score()
)
assert(evalTag() == 7)
```

```hir
;; hir -O0 fn=evalTag
fn evalTag () -> int {io}
  (set-name curTag (record-new Tag "c" 7:int))
  (set-name curMetric (nonnull name(curTag)))
  (call-iface name(curMetric).score)
```

```hir
;; hir -O1,-O2 fn=evalTag
fn evalTag () -> int {io}
  (set-name curTag (record-new Tag "c" 7:int))
  (set-name curMetric (nonnull name(curTag)))
  (call-iface name(curMetric).score)
```

```wat
;; wat -O1,-O2 module
(module
  (type $t1 (func (result (ref null $Any))))
  (type $t2 (func (param (ref $Object)) (result i32)))
  (type $ITable_0_Metric (sub final $ITableBase (struct (field $m_score (ref $t2)))))
  (type $C0_Tag (sub final $Object (struct (field $vtable (ref $VTable)) (field $f_label (ref null $String)) (field $f_n i32))))
  (type $t3 (func (param (ref null $Any)) (param i32) (result (ref $C0_Tag))))
  (type $t4 (func (param i32) (result i32)))
  (type $t5 (func (result externref)))
  (global $M0_state (mut i32) (i32.const 0))
  (global $M0_mod (mut (ref null $ModuleVal)) (ref.null $ModuleVal))
  (global $M0_g_Metric (mut (ref null $Any)) (ref.null $Any))
  (global $M0_g_Tag (mut (ref null $Any)) (ref.null $Any))
  (global $M0_g_curTag (mut (ref null $C0_Tag)) (ref.null $C0_Tag))
  (global $M0_g_curMetric (mut (ref null $Object)) (ref.null $Object))
  (global $M0_g_evalTag (mut (ref null $Any)) (ref.null $Any))
  (global $G_IFACE_0 (mut (ref null $IfaceVal)) (ref.null $IfaceVal))
  (global $G_VT_C0_Tag (mut (ref null $VTable)) (ref.null $VTable))
  (global $G_CLS_C0_Tag (mut (ref null $ClassVal)) (ref.null $ClassVal))
  (global $G_M0_fn4_evalTag (mut (ref null $FnBase)) (ref.null $FnBase))
  (global $S_1 (mut (ref null $String)) (ref.null $String))
  (global $S_2 (mut (ref null $String)) (ref.null $String))
  (global $S_3 (mut (ref null $String)) (ref.null $String))
  (global $S_4 (mut (ref null $String)) (ref.null $String))
  (global $S_5 (mut (ref null $String)) (ref.null $String))
  (global $S_6 (mut (ref null $String)) (ref.null $String))
  (global $S_7 (mut (ref null $String)) (ref.null $String))
  (global $S_8 (mut (ref null $String)) (ref.null $String))
  (global $S_9 (mut (ref null $String)) (ref.null $String))
  (global $S_10 (mut (ref null $String)) (ref.null $String))
  (global $S_11 (mut (ref null $String)) (ref.null $String))
  (global $S_12 (mut (ref null $String)) (ref.null $String))
  (global $S_13 (mut (ref null $String)) (ref.null $String))
  (global $S_14 (mut (ref null $String)) (ref.null $String))
  (global $S_15 (mut (ref null $String)) (ref.null $String))
  (global $S_16 (mut (ref null $String)) (ref.null $String))
  (global $S_17 (mut (ref null $String)) (ref.null $String))
  (global $S_18 (mut (ref null $String)) (ref.null $String))
  (global $S_19 (mut (ref null $String)) (ref.null $String))
  (export "_start" (func $_start))
  (export "_babble_run" (func $_babble_run))
  (export "_babble_error_site" (func $_babble_error_site))
  (export "_babble_result_len" (func $_babble_result_len))
  (export "_babble_result_char" (func $_babble_result_char))
  (export "_babble_error_len" (func $_babble_error_len))
  (export "_babble_error_char" (func $_babble_error_char))
  (export "_babble_result_js" (func $_babble_result_js))
  (export "_babble_error_js" (func $_babble_error_js))
  (func $M0_init (result (ref null $Any)))
  (func $C0_Tag$new (param $label (ref null $Any)) (param $n i32) (result (ref $C0_Tag)))
  (func $C0_Tag$ctor_generic (param $self (ref $FnBase)) (param $args (ref $AnyArr)) (param $names (ref null $AnyArr)) (result (ref null $Any)))
  (func $C0_Tag$equals (param $self (ref $Object)) (param $other (ref null $Any)) (result i32))
  (func $C0_Tag$same (param $self (ref $Object)) (param $other (ref null $Any)) (result i32))
  (func $C0_Tag$hashCode (param $self (ref $Object)) (result i32))
  (func $C0_Tag$toString (param $self (ref $Object)) (result (ref $String)))
  (func $C0_Tag$getMember (param $self (ref $Object)) (param $name (ref $String)) (result (ref null $Any)))
  (func $C0_Tag$setMember (param $self (ref $Object)) (param $name (ref $String)) (param $val (ref null $Any)) (result (ref null $Any)))
  (func $C0_Tag$op (param $self (ref $Object)) (param $op (ref $String)) (param $rhs (ref null $Any)) (result (ref null $Any)))
  (func $M0_fn3_score (param $$thisObj (ref $Object)) (result i32))
  (func $M0_fn4_evalTag (result i32))
  (func $M0_fn4_evalTag$generic (param $self (ref $FnBase)) (param $args (ref $AnyArr)) (param $names (ref null $AnyArr)) (result (ref null $Any)))
  (func $C0_bm_score (param $self (ref $FnBase)) (param $args (ref $AnyArr)) (param $names (ref null $AnyArr)) (result (ref null $Any)))
  (func $_start)
  (func $_babble_run (result i32))
  (func $_babble_error_site (result i32))
  (func $_babble_result_len (result i32))
  (func $_babble_result_char (param $i i32) (result i32))
  (func $_babble_error_len (result i32))
  (func $_babble_error_char (param $i i32) (result i32))
  (func $_babble_result_js (result externref))
  (func $_babble_error_js (result externref))
)
```

## Typed array module vars narrow integer and half-float arrays

```babble
# skip interpreter-lean: unsupported: type float16
var weights: array of int = array.of(10, 20)
def halves: array of float16 = array.of(float16(2.5))
def evalArrays = fn io (): double -> (
    weights = array.of(30, 40)
    weights.get(1) + double(halves.get(0))
)
assert(evalArrays() == 42.5)
```

```hir
;; hir -O0,-O1,-O2 fn=evalArrays
fn evalArrays () -> double {io}
  (set-name weights (array-new OF 30:int 40:int))
  (+:double (convert[double] (array-op GET name(weights) 1:int)) (proven-convert[double] (array-op GET name(halves) 0:int)))
```

```wat
;; wat -O1,-O2 fn=evalArrays
(func $M0_fn1_evalArrays (type $t1) (result f64)
  (local $$ae0 i32)
  (local $$ae1 i32)
  (local $$arr0 (ref null $I32Arr))
  (local $$idx0 i32)
  (local $$arr1 (ref null $I16Arr))
  (local $$idx1 i32)
  i32.const 30
  local.set 0
  i32.const 40
  local.set 1
  global.get $TD_int
  ref.as_non_null
  i32.const 0
  local.get 0
  local.get 1
  array.new_fixed $I32Arr 2
  struct.new $IntArray
  global.set $M0_g_weights
  global.get $M0_g_weights
  struct.get $IntArray 2
  local.set 2
  i32.const 1
  local.tee 3
  local.get 2
  array.len
  i32.const 5
  call $arr_check_bounds
  local.get 2
  ref.as_non_null
  local.get 3
  array.get $I32Arr
  f64.convert_i32_s
  global.get $M0_g_halves
  struct.get $Float16Array 2
  local.set 4
  i32.const 0
  local.tee 5
  local.get 4
  array.len
  i32.const 5
  call $arr_check_bounds
  local.get 4
  ref.as_non_null
  local.get 5
  array.get_u $I16Arr
  call $f16_to_f32
  f64.promote_f32
  f64.add
)
```

## Enum match on a typed module var uses a typed scrutinee local

```babble
# skip interpreter-lean: unsupported: 'match'
def Mode = enum ( def FAST; def SAFE; def IDLE )
var mode: Mode = Mode.SAFE
def pickMode = fn io (x: int): int -> (
    match mode
    case Mode.FAST if x > 0 then (1)
    case Mode.FAST then (2)
    case Mode.SAFE then (3)
    case Mode.IDLE then (4)
)
assert(pickMode(1) == 3)
```

```hir
;; hir -O0 fn=pickMode
fn pickMode (x:int) -> int {io}
  (match name(mode)
    (case (babble-enum Mode.FAST#0) if (>:bool var(x) 0:int) (block 1:int))
    (case (babble-enum Mode.FAST#0) (block 2:int))
    (case (babble-enum Mode.SAFE#1) (block 3:int))
    (case (babble-enum Mode.IDLE#2) (block 4:int)))
```

```hir
;; hir -O1,-O2 fn=pickMode
fn pickMode (x:int) -> int {io nothrow}
  (match name(mode)
    (case (babble-enum Mode.FAST#0) if (>:bool var(x) 0:int) 1:int)
    (case (babble-enum Mode.FAST#0) 2:int)
    (case (babble-enum Mode.SAFE#1) 3:int)
    (case (babble-enum Mode.IDLE#2) 4:int))
```

```wat
;; wat -O1 fn=pickMode
(func $M0_fn2_pickMode (type $t1) (param $x i32) (result i32)
  (local $v_$match (ref null $C0_Mode))
  (local $$eOrd i32)
  global.get $M0_g_mode
  local.set 1
  block (result i32)
    local.get 1
    ref.is_null
    if (result i32)
      i32.const 0
    else
      local.get 1
      global.get $G_E0_Mode_FAST
      ref.eq
    end
    if
      local.get 0
      i32.const 0
      i32.gt_s
      if
        i32.const 1
        br 2
      end
    end
    local.get 1
    ref.is_null
    i32.eqz
    if
      local.get 1
      struct.get $C0_Mode 2
      local.set 2
      block
        block
          block
            block
              local.get 2
              br_table 0 1 2 3
            end
            i32.const 2
            br 4
          end
          i32.const 3
          br 3
        end
        i32.const 4
        br 2
      end
    end
    unreachable
  end
)
```

## Cross-module exported primitives, flagsets, and typed references link directly

```babble
# babble module=tmg_lib.ba
export def Kind = enum ( def A; def B )
export def Box = record (v: int)
export def seed: int = 12 + 3
export def flags: flagset of Kind = flagset(Kind.B)
export def box: Box = Box(27)
```

```babble
# babble module=tmg_alt.ba
export def seed: int = 9
```

```babble
# skip interpreter-lean: virtual modules
def lib = import("tmg_lib.ba")
def alt = import("tmg_alt.ba")
def pick = fn io (b: bool): int -> ((if b then (lib) else (alt)).seed)
assert(lib.seed + lib.box.v == 42)
assert(lib.Kind.B in lib.flags and pick(true) == 15)
```

```hir
;; hir -O0 top-level
top-level:
  (def lib (call name(import) "tmg_lib.ba"))
  (def alt (call name(import) "tmg_alt.ba"))
  (def pick (fn-ref pick))
  (call name(assert) (==:bool (+:int (export name(lib).seed) (get-field (export name(lib).box).v)) 42:int))
  (call name(assert) (and (!=:bool (&:int (flagset-op.enum_bit Kind (enum-const Kind.B#1)) (export name(lib).flags)) 0:int) (==:bool (call-fn pick true:bool) 15:int)))
```

```hir
;; hir -O1 top-level
top-level:
  (def lib (call name(import) "tmg_lib.ba"))
  (def alt (call name(import) "tmg_alt.ba"))
  (def pick (fn-ref pick))
  (call name(assert) (==:bool (+:int (get-field (export name(lib).box).v) 15:int) 42:int))
  (call name(assert) (and (!=:bool (&:int 2:int (export name(lib).flags)) 0:int) (==:bool (call-fn pick true:bool) 15:int)))
```

```hir
;; hir -O2 top-level
top-level:
  (def lib (call name(import) "tmg_lib.ba"))
  (def alt (call name(import) "tmg_alt.ba"))
  (def pick (fn-ref pick))
  (call name(assert) (==:bool (+:int (get-field (export name(lib).box).v) 15:int) 42:int))
  (call name(assert) (and (!=:bool (&:int 2:int (export name(lib).flags)) 0:int) (==:bool (call-fn pick$cc0_true) 15:int)))
```

```wat
;; wat -O2 top-level
(func $M0_init (type $t1) (result (ref null $Any))
  (local $$modExp (ref null $AnyArr))
  (local $$modRes (ref null $Any))
  (local $$modExn exnref)
  global.get $M0_state
  if
    ref.null $Any
    return
  end
  i32.const 1
  global.set $M0_state
  i32.const 0
  array.new_default $AnyArr
  local.set 0
  i32.const 0
  global.get $S_1
  ref.as_non_null
  local.get 0
  ref.as_non_null
  array.new_fixed $AnyArr 0
  struct.new $ModuleVal
  global.set $M0_mod
  block
    block (result exnref)
      try_table (catch_all_ref 0)
        call $M2_init
        drop
        global.get $M2_mod
        ref.as_non_null
        global.set $M0_g_lib
        call $M1_init
        drop
        global.get $M1_mod
        ref.as_non_null
        global.set $M0_g_alt
        global.get $G_M0_fn1_pick
        ref.as_non_null
        global.set $M0_g_pick
        global.get $M2_g_box
        struct.get $C1_Box 1
        i32.const 15
        i32.add
        i32.const 42
        i32.eq
        call $box_bool
        ref.null $Any
        global.get $S_2
        ref.as_non_null
        i32.const 1
        call $assert_fn
        drop
        i32.const 2
        global.get $M2_g_flags
        i32.and
        i32.const 0
        i32.ne
        if (result i32)
          call $M0_fn2_pick_cc0_true
          i32.const 15
          i32.eq
        else
          i32.const 0
        end
        call $box_bool
        ref.null $Any
        global.get $S_3
        ref.as_non_null
        i32.const 2
        call $assert_fn
        call $box_bool
        local.set 1
      end
      br 1
    end
    local.set 2
    i32.const 0
    global.set $M0_state
    local.get 2
    ref.as_non_null
    throw_ref
  end
  i32.const 2
  global.set $M0_state
  local.get 1
)
```

## Top-level destructuring and block-scoped namespace shadowing

```babble
# skip interpreter-lean: unsupported: 'def' destructuring
def (left, right) = tuple(19, 23)
var x: int = left + right
def shadowed = (
    def x = "local"
    x.length()
)
x += shadowed
assert(x == 47)
```

```hir
;; hir -O0 top-level
top-level:
  (block
    (def $destr_1 (core-new tuple 19:int 23:int))
    (def left (core-call tuple.get var($destr_1) 0:int))
    (def right (core-call tuple.get var($destr_1) 1:int)))
  (def x (+:int name(left) name(right)))
  (def shadowed
    (block
      (def x "local")
      (jcall String.length var(x))))
  (set-name x += name(shadowed))
  (call name(assert) (==:bool name(x) 47:int))
```

```hir
;; hir -O1,-O2 top-level
top-level:
  (block
    (def $destr_1 (core-new tuple 19:int 23:int))
    (def left (core-call tuple.get var($destr_1) 0:int))
    (def right (core-call tuple.get var($destr_1) 1:int)))
  (def x (+:int name(left) name(right)))
  (def shadowed 5:int)
  (set-name x += 5:int)
  (call name(assert) (==:bool name(x) 47:int))
```

## Forward read of a module var before its definition throws

```babble
# skip interpreter-lean: expects a front-end error
def readLate = fn io (): int -> (late)
var early: int = readLate()
var late: int = 99
assert(early == late)
```

```error
Name used before definition: late
```

```wat
;; wat -O1,-O2 fn=readLate
(func $M0_fn1_readLate (type $EnvArgsCount) (result i32)
  global.get $M0_gd_late
  i32.eqz
  if
    global.get $S_1
    ref.as_non_null
    i32.const 1
    call $throw_msg
    unreachable
  end
  global.get $M0_g_late
)
```

## Forward assignment to a module var before its definition throws

```babble
# skip interpreter-lean: expects a front-end error
def writeLate = fn io (): int -> (
    late = 7
    late
)
def _trap = writeLate()
var late: int = 1
```

```error
Name used before definition: late
```

## Forward compound assignment to a module var before its definition throws

```babble
# skip interpreter-lean: expects a front-end error
def addLate = fn io (): int -> (
    late += 3
    late
)
def _trap = addLate()
var late: int = 1
```

```error
Name used before definition: late
```

## Forward read through an overloaded operator before definition throws

```babble
# skip interpreter-lean: expects a front-end error
def Sneaky = class () (
    def plus = fn io (x: int): int -> (late + x)
)
def _trap = Sneaky() + 1
var late: int = 1
```

```error
Name used before definition: late
```

## Retried module initialization resets its definition guard

```babble
# babble module=tmg_retry_state.ba
var n = 0
export def next = fn io (): int -> (
    n += 1
    n
)
```

```babble
# babble module=tmg_flaky.ba
def st = import("tmg_retry_state.ba")
def attempt = st.next()
def readVal = fn io (): int -> (val)
def _check = if attempt == 2 then (readVal()) else (0)
var val: int = 77
def _fail = if attempt == 1 then (throw exception("first fail")) else (0)
export def bump = fn io (): int -> (
    val += 1
    val
)
```

```babble
# skip interpreter-lean: virtual modules
def firstErr =
    try (
        def _m = import("tmg_flaky.ba")
        "none"
    ) catch e: exception (
        e.getMessage() otherwise ""
    )
assert(firstErr.startsWith("first fail"))
def _second = import("tmg_flaky.ba")
```

```error
Name used before definition: val
```
