# WebAssembly 3.0 itable slots: shared methods, unboxed companions and defaults

References: BIP025-I5, BIP025-D7, BIP061-I7

## One exact-match method fills slots of two interfaces (BIP025-D7)

```babble
def Area = interface (
    def area: fn (): double
)
def Shape = interface extends Area (
    def sides: fn (): int
)
def Sized = interface (
    def area: fn (): double
)
def Sq = record (s: double) implements Shape, Sized (
    def area = fn (): double -> (this.s * this.s)
    def sides = fn (): int -> (4)
)
def a: Area = Sq(3.0)
def z: Sized = Sq(2.0)
assert(a.area() + z.area() == 13.0)
```

```hir
;; hir -O0,-O1 fn=Sq.area
fn Sq.area () -> double {nothrow unique}
  (*:double (get-this-field s) (get-this-field s))
```

```hir
;; hir -O2 fn=Sq.area
fn Sq.area () -> double {nothrow unique}
  (block
    (def $cse0 (get-this-field s))
    (*:double var($cse0) var($cse0)))
```

```wat
;; wat -O1 fn=area
(func $M0_fn5_area (type $t1) (param $$thisObj (ref $Object)) (result f64)
    (local $$this (ref null $C0_Sq))
    (local $v_$recurse (ref null $Any))
    local.get 0
    ref.cast (ref $C0_Sq)
    local.set 1
    local.get 1
    struct.get $C0_Sq 1
    local.get 1
    struct.get $C0_Sq 1
    f64.mul
  )
  (func $C0_bm_area (type $GenericCallSig) (param $self (ref $FnBase)) (param $args (ref $AnyArr)) (param $names (ref null $AnyArr)) (result (ref null $Any))
    (local $argLen i32)
    (local $optMask i32)
    (local $idx i32)
    (local $nameAny (ref null $Any))
    (local $valAny (ref null $Any))
    local.get 1
    array.len
    local.set 3
    local.get 2
    ref.is_null
    if
    else
      i32.const 0
      local.set 5
      loop
        local.get 5
        local.get 3
        i32.lt_s
        if
          local.get 1
          local.get 5
          array.get $AnyArr
          local.set 7
          local.get 2
          ref.as_non_null
          local.get 5
          array.get $AnyArr
          local.tee 6
          ref.is_null
          if
          else
          end
          local.get 5
          i32.const 1
          i32.add
          local.set 5
          br 1
        end
      end
    end
    local.get 0
    ref.cast (ref $BoundMethod)
    struct.get $BoundMethod 3
    ref.cast (ref $C0_Sq)
    call $M0_fn5_area
    call $box_double
  )
```

## Unboxed-record companions fill itable slots without a thunk (BIP025-D7, BIP061-I7)

```babble
def V = record (x: double, y: double)
def S = interface (
    def d: fn (p: V): double
)
def C = class (def r: double) implements S (
    def d = fn (p: V): double -> (p.x * p.y - this.r)
)
def s: S = C(1.0)
assert(s.d(V(2.0, 3.0)) == 5.0)
```

```hir
;; hir -O0,-O1,-O2 fn=C.d
fn C.d (p:obj) -> double {nothrow unique}
  (-:double (*:double (get-field var(p).x) (get-field var(p).y)) (get-this-field r))
```

```wat
;; wat -O1,-O2 module
(module
  (type $t1 (func (result (ref null $Any))))
  (type $t2 (func (param (ref $Object)) (param (ref null $Any)) (result f64)))
  (type $t3 (func (param (ref $Object)) (param f64) (param f64) (result f64)))
  (type $ITable_0_S (sub final $ITableBase (struct (field $m_d (ref $t2)) (field $m_d_u0 (ref $t3)))))
  (rec
    (type $C0_V (sub final $Object (struct (field $vtable (ref $VTable)) (field $f_x f64) (field $f_y f64))))
    (type $C1_C (sub final $IdObject (struct (field $vtable (ref $VTable)) (field $$ihash (mut i32)) (field $f_r f64))))
  )
  (type $t4 (func (param f64) (param f64) (result (ref $C0_V))))
  (type $t5 (func (param f64) (result (ref $C1_C))))
  (type $t6 (func (param i32) (result i32)))
  (type $t7 (func (result externref)))
  (global $M0_state (mut i32) (i32.const 0))
  (global $M0_mod (mut (ref null $ModuleVal)) (ref.null $ModuleVal))
  (global $M0_g_V (mut (ref null $Any)) (ref.null $Any))
  (global $M0_g_S (mut (ref null $Any)) (ref.null $Any))
  (global $M0_g_C (mut (ref null $Any)) (ref.null $Any))
  (global $M0_g_s (mut (ref null $Any)) (ref.null $Any))
  (global $G_IFACE_0 (mut (ref null $IfaceVal)) (ref.null $IfaceVal))
  (global $G_IFACE_INIT_0 (mut i32) (i32.const 0))
  (global $G_VT_C0_V (mut (ref null $VTable)) (ref.null $VTable))
  (global $G_CLS_C0_V (mut (ref null $ClassVal)) (ref.null $ClassVal))
  (global $G_CLS_INIT_C0_V (mut i32) (i32.const 0))
  (global $G_VT_C1_C (mut (ref null $VTable)) (ref.null $VTable))
  (global $G_CLS_C1_C (mut (ref null $ClassVal)) (ref.null $ClassVal))
  (global $G_CLS_INIT_C1_C (mut i32) (i32.const 0))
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
  (global $S_20 (mut (ref null $String)) (ref.null $String))
  (global $S_21 (mut (ref null $String)) (ref.null $String))
  (global $S_22 (mut (ref null $String)) (ref.null $String))
  (global $S_23 (mut (ref null $String)) (ref.null $String))
  (export "_start" (func $_start))
  (export "_babble_run" (func $_babble_run))
  (export "_babble_error_site" (func $_babble_error_site))
  (export "_babble_result_len" (func $_babble_result_len))
  (export "_babble_result_char" (func $_babble_result_char))
  (export "_babble_error_len" (func $_babble_error_len))
  (export "_babble_error_char" (func $_babble_error_char))
  (export "_babble_result_js" (func $_babble_result_js))
  (export "_babble_error_js" (func $_babble_error_js))
  (func $M0_init (type $t1) (result (ref null $Any)))
  (func $C0_V$new (type $t4) (param $x f64) (param $y f64) (result (ref $C0_V)))
  (func $C0_V$ctor_generic (type $GenericCallSig) (param $self (ref $FnBase)) (param $args (ref $AnyArr)) (param $names (ref null $AnyArr)) (result (ref null $Any)))
  (func $C0_V$equals (type $EqFnSig) (param $self (ref $Object)) (param $other (ref null $Any)) (result i32))
  (func $C0_V$same (type $EqFnSig) (param $self (ref $Object)) (param $other (ref null $Any)) (result i32))
  (func $C0_V$hashCode (type $HashFnSig) (param $self (ref $Object)) (result i32))
  (func $C0_V$toString (type $ToStrFnSig) (param $self (ref $Object)) (result (ref $String)))
  (func $C0_V$getMember (type $GetMemFnSig) (param $self (ref $Object)) (param $name (ref $String)) (result (ref null $Any)))
  (func $C0_V$setMember (type $SetMemFnSig) (param $self (ref $Object)) (param $name (ref $String)) (param $val (ref null $Any)) (result (ref null $Any)))
  (func $C0_V$op (type $OpFnSig) (param $self (ref $Object)) (param $op (ref $String)) (param $rhs (ref null $Any)) (result (ref null $Any)))
  (func $C1_C$new (type $t5) (param $r f64) (result (ref $C1_C)))
  (func $C1_C$ctor_generic (type $GenericCallSig) (param $self (ref $FnBase)) (param $args (ref $AnyArr)) (param $names (ref null $AnyArr)) (result (ref null $Any)))
  (func $C1_C$equals (type $EqFnSig) (param $self (ref $Object)) (param $other (ref null $Any)) (result i32))
  (func $C1_C$hashCode (type $HashFnSig) (param $self (ref $Object)) (result i32))
  (func $C1_C$toString (type $ToStrFnSig) (param $self (ref $Object)) (result (ref $String)))
  (func $C1_C$getMember (type $GetMemFnSig) (param $self (ref $Object)) (param $name (ref $String)) (result (ref null $Any)))
  (func $C1_C$setMember (type $SetMemFnSig) (param $self (ref $Object)) (param $name (ref $String)) (param $val (ref null $Any)) (result (ref null $Any)))
  (func $C1_C$op (type $OpFnSig) (param $self (ref $Object)) (param $op (ref $String)) (param $rhs (ref null $Any)) (result (ref null $Any)))
  (func $M0_fn4_d (type $t2) (param $$thisObj (ref $Object)) (param $p (ref null $Any)) (result f64))
  (func $M0_fn5_d_u0 (type $t3) (param $$thisObj (ref $Object)) (param $p$x f64) (param $p$y f64) (result f64))
  (func $C1_bm_d (type $GenericCallSig) (param $self (ref $FnBase)) (param $args (ref $AnyArr)) (param $names (ref null $AnyArr)) (result (ref null $Any)))
  (func $_start (type $EnvCaptureStack))
  (func $_babble_run (type $EnvArgsCount) (result i32))
  (func $_babble_error_site (type $EnvArgsCount) (result i32))
  (func $_babble_result_len (type $EnvArgsCount) (result i32))
  (func $_babble_result_char (type $t6) (param $i i32) (result i32))
  (func $_babble_error_len (type $EnvArgsCount) (result i32))
  (func $_babble_error_char (type $t6) (param $i i32) (result i32))
  (func $_babble_result_js (type $t7) (result externref))
  (func $_babble_error_js (type $t7) (result externref))
)
```

## An escaping implementer keeps a boxing companion thunk (BIP025-D7, BIP061-I7)

```babble
def V = record (x: double, y: double)
def S = interface (
    def d: fn io (p: V): double
)
var last: V? = null
def E = class () implements S (
    def d = fn io (p: V): double -> (
        last = p
        p.x
    )
)
def s: S = E()
assert(s.d(V(2.0, 3.0)) == 2.0)
```

```hir
;; hir -O0,-O1,-O2 fn=E.d
fn E.d (p:obj) -> double {io}
  (set-name last var(p))
  (get-field var(p).x)
```

```wat
;; wat -O1,-O2 module
(module
  (type $t1 (func (result (ref null $Any))))
  (type $t2 (func (param (ref $Object)) (param (ref null $Any)) (result f64)))
  (type $t3 (func (param (ref $Object)) (param f64) (param f64) (result f64)))
  (type $ITable_0_S (sub final $ITableBase (struct (field $m_d (ref $t2)) (field $m_d_u0 (ref $t3)))))
  (rec
    (type $C0_V (sub final $Object (struct (field $vtable (ref $VTable)) (field $f_x f64) (field $f_y f64))))
    (type $C1_E (sub final $IdObject (struct (field $vtable (ref $VTable)) (field $$ihash (mut i32)))))
  )
  (type $t4 (func (param f64) (param f64) (result (ref $C0_V))))
  (type $t5 (func (result (ref $C1_E))))
  (type $t6 (func (param i32) (result i32)))
  (type $t7 (func (result externref)))
  (global $M0_state (mut i32) (i32.const 0))
  (global $M0_mod (mut (ref null $ModuleVal)) (ref.null $ModuleVal))
  (global $M0_g_V (mut (ref null $Any)) (ref.null $Any))
  (global $M0_g_S (mut (ref null $Any)) (ref.null $Any))
  (global $M0_g_last (mut (ref null $Any)) (ref.null $Any))
  (global $M0_g_E (mut (ref null $Any)) (ref.null $Any))
  (global $M0_g_s (mut (ref null $Any)) (ref.null $Any))
  (global $G_IFACE_0 (mut (ref null $IfaceVal)) (ref.null $IfaceVal))
  (global $G_IFACE_INIT_0 (mut i32) (i32.const 0))
  (global $G_VT_C0_V (mut (ref null $VTable)) (ref.null $VTable))
  (global $G_CLS_C0_V (mut (ref null $ClassVal)) (ref.null $ClassVal))
  (global $G_CLS_INIT_C0_V (mut i32) (i32.const 0))
  (global $G_VT_C1_E (mut (ref null $VTable)) (ref.null $VTable))
  (global $G_CLS_C1_E (mut (ref null $ClassVal)) (ref.null $ClassVal))
  (global $G_CLS_INIT_C1_E (mut i32) (i32.const 0))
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
  (global $S_20 (mut (ref null $String)) (ref.null $String))
  (global $S_21 (mut (ref null $String)) (ref.null $String))
  (global $S_22 (mut (ref null $String)) (ref.null $String))
  (export "_start" (func $_start))
  (export "_babble_run" (func $_babble_run))
  (export "_babble_error_site" (func $_babble_error_site))
  (export "_babble_result_len" (func $_babble_result_len))
  (export "_babble_result_char" (func $_babble_result_char))
  (export "_babble_error_len" (func $_babble_error_len))
  (export "_babble_error_char" (func $_babble_error_char))
  (export "_babble_result_js" (func $_babble_result_js))
  (export "_babble_error_js" (func $_babble_error_js))
  (func $M0_init (type $t1) (result (ref null $Any)))
  (func $C0_V$new (type $t4) (param $x f64) (param $y f64) (result (ref $C0_V)))
  (func $C0_V$ctor_generic (type $GenericCallSig) (param $self (ref $FnBase)) (param $args (ref $AnyArr)) (param $names (ref null $AnyArr)) (result (ref null $Any)))
  (func $C0_V$equals (type $EqFnSig) (param $self (ref $Object)) (param $other (ref null $Any)) (result i32))
  (func $C0_V$same (type $EqFnSig) (param $self (ref $Object)) (param $other (ref null $Any)) (result i32))
  (func $C0_V$hashCode (type $HashFnSig) (param $self (ref $Object)) (result i32))
  (func $C0_V$toString (type $ToStrFnSig) (param $self (ref $Object)) (result (ref $String)))
  (func $C0_V$getMember (type $GetMemFnSig) (param $self (ref $Object)) (param $name (ref $String)) (result (ref null $Any)))
  (func $C0_V$setMember (type $SetMemFnSig) (param $self (ref $Object)) (param $name (ref $String)) (param $val (ref null $Any)) (result (ref null $Any)))
  (func $C0_V$op (type $OpFnSig) (param $self (ref $Object)) (param $op (ref $String)) (param $rhs (ref null $Any)) (result (ref null $Any)))
  (func $C1_E$new (type $t5) (result (ref $C1_E)))
  (func $C1_E$ctor_generic (type $GenericCallSig) (param $self (ref $FnBase)) (param $args (ref $AnyArr)) (param $names (ref null $AnyArr)) (result (ref null $Any)))
  (func $C1_E$equals (type $EqFnSig) (param $self (ref $Object)) (param $other (ref null $Any)) (result i32))
  (func $C1_E$hashCode (type $HashFnSig) (param $self (ref $Object)) (result i32))
  (func $C1_E$toString (type $ToStrFnSig) (param $self (ref $Object)) (result (ref $String)))
  (func $C1_E$getMember (type $GetMemFnSig) (param $self (ref $Object)) (param $name (ref $String)) (result (ref null $Any)))
  (func $C1_E$setMember (type $SetMemFnSig) (param $self (ref $Object)) (param $name (ref $String)) (param $val (ref null $Any)) (result (ref null $Any)))
  (func $C1_E$op (type $OpFnSig) (param $self (ref $Object)) (param $op (ref $String)) (param $rhs (ref null $Any)) (result (ref null $Any)))
  (func $M0_fn4_d (type $t2) (param $$thisObj (ref $Object)) (param $p (ref null $Any)) (result f64))
  (func $C1_bm_d (type $GenericCallSig) (param $self (ref $FnBase)) (param $args (ref $AnyArr)) (param $names (ref null $AnyArr)) (result (ref null $Any)))
  (func $thunk_C1_I0_d_u0 (type $t3) (param (ref $Object)) (param f64) (param f64) (result f64))
  (func $dispatch_I0_S_d_u0 (type $t3) (param $$recv (ref $Object)) (param $$a1 f64) (param $$a2 f64) (result f64))
  (func $_start (type $EnvCaptureStack))
  (func $_babble_run (type $EnvArgsCount) (result i32))
  (func $_babble_error_site (type $EnvArgsCount) (result i32))
  (func $_babble_result_len (type $EnvArgsCount) (result i32))
  (func $_babble_result_char (type $t6) (param $i i32) (result i32))
  (func $_babble_error_len (type $EnvArgsCount) (result i32))
  (func $_babble_error_char (type $t6) (param $i i32) (result i32))
  (func $_babble_result_js (type $t7) (result externref))
  (func $_babble_error_js (type $t7) (result externref))
)
```

```wat
;; wat -O1,-O2 fn=d_u0
(func $thunk_C1_I0_d_u0 (type $t1) (param (ref $Object)) (param f64) (param f64) (result f64)
    local.get 0
    local.get 1
    local.get 2
    call $C0_V$new
    local.get 0
    struct.get $Object 0
    struct.get $VTable 4
    ref.as_non_null
    i32.const 0
    array.get $ITableArr
    ref.cast (ref $ITable_0_S)
    struct.get $ITable_0_S 0
    call_ref $t2
  )
  (func $dispatch_I0_S_d_u0 (type $t1) (param $$recv (ref $Object)) (param $$a1 f64) (param $$a2 f64) (result f64)
    block
      block
        local.get 0
        struct.get $Object 0
        struct.get $VTable 0
        i32.const 1
        i32.sub
        br_table 0 1
      end
      local.get 0
      local.get 1
      local.get 2
      return_call $thunk_C1_I0_d_u0
    end
    local.get 0
    local.get 1
    local.get 2
    local.get 0
    struct.get $Object 0
    struct.get $VTable 4
    ref.as_non_null
    i32.const 0
    array.get $ITableArr
    ref.cast (ref $ITable_0_S)
    struct.get $ITable_0_S 1
    return_call_ref $t1
  )
```

## Interface default methods fill itable slots without a thunk (BIP025-D7)

```babble
def G = interface (
    def n: fn (): int
    def twice = fn (): int -> (this.n() * 2)
)
def K = record (v: int) implements G (
    def n = fn (): int -> (this.v)
)
def g: G = K(4)
assert(g.twice() == 8)
```

```hir
;; hir -O0,-O1,-O2 fn=G.twice
fn twice () -> int {pure}
  (*:int (call-iface this.n) 2:int)
```

```wat
;; wat -O1,-O2 module
(module
  (type $t1 (func (result (ref null $Any))))
  (type $t2 (func (param (ref $Object)) (result i32)))
  (type $ITable_0_G (sub final $ITableBase (struct (field $m_n (ref $t2)) (field $m_twice (ref $t2)))))
  (type $C0_K (sub final $Object (struct (field $vtable (ref $VTable)) (field $f_v i32))))
  (type $t3 (func (param i32) (result (ref $C0_K))))
  (type $t4 (func (param i32) (result i32)))
  (type $t5 (func (result externref)))
  (global $M0_state (mut i32) (i32.const 0))
  (global $M0_mod (mut (ref null $ModuleVal)) (ref.null $ModuleVal))
  (global $M0_g_G (mut (ref null $Any)) (ref.null $Any))
  (global $M0_g_K (mut (ref null $Any)) (ref.null $Any))
  (global $M0_g_g (mut (ref null $Any)) (ref.null $Any))
  (global $G_IFACE_0 (mut (ref null $IfaceVal)) (ref.null $IfaceVal))
  (global $G_IFACE_INIT_0 (mut i32) (i32.const 0))
  (global $G_VT_C0_K (mut (ref null $VTable)) (ref.null $VTable))
  (global $G_CLS_C0_K (mut (ref null $ClassVal)) (ref.null $ClassVal))
  (global $G_CLS_INIT_C0_K (mut i32) (i32.const 0))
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
  (export "_start" (func $_start))
  (export "_babble_run" (func $_babble_run))
  (export "_babble_error_site" (func $_babble_error_site))
  (export "_babble_result_len" (func $_babble_result_len))
  (export "_babble_result_char" (func $_babble_result_char))
  (export "_babble_error_len" (func $_babble_error_len))
  (export "_babble_error_char" (func $_babble_error_char))
  (export "_babble_result_js" (func $_babble_result_js))
  (export "_babble_error_js" (func $_babble_error_js))
  (func $M0_init (type $t1) (result (ref null $Any)))
  (func $C0_K$new (type $t3) (param $v i32) (result (ref $C0_K)))
  (func $C0_K$ctor_generic (type $GenericCallSig) (param $self (ref $FnBase)) (param $args (ref $AnyArr)) (param $names (ref null $AnyArr)) (result (ref null $Any)))
  (func $C0_K$equals (type $EqFnSig) (param $self (ref $Object)) (param $other (ref null $Any)) (result i32))
  (func $C0_K$same (type $EqFnSig) (param $self (ref $Object)) (param $other (ref null $Any)) (result i32))
  (func $C0_K$hashCode (type $HashFnSig) (param $self (ref $Object)) (result i32))
  (func $C0_K$toString (type $ToStrFnSig) (param $self (ref $Object)) (result (ref $String)))
  (func $C0_K$getMember (type $GetMemFnSig) (param $self (ref $Object)) (param $name (ref $String)) (result (ref null $Any)))
  (func $C0_K$setMember (type $SetMemFnSig) (param $self (ref $Object)) (param $name (ref $String)) (param $val (ref null $Any)) (result (ref null $Any)))
  (func $C0_K$op (type $OpFnSig) (param $self (ref $Object)) (param $op (ref $String)) (param $rhs (ref null $Any)) (result (ref null $Any)))
  (func $M0_fn2_twice (type $t2) (param $$this (ref $Object)) (result i32))
  (func $M0_fn4_n (type $t2) (param $$thisObj (ref $Object)) (result i32))
  (func $C0_bm_n (type $GenericCallSig) (param $self (ref $FnBase)) (param $args (ref $AnyArr)) (param $names (ref null $AnyArr)) (result (ref null $Any)))
  (func $C0_bm_def_twice (type $GenericCallSig) (param $self (ref $FnBase)) (param $args (ref $AnyArr)) (param $names (ref null $AnyArr)) (result (ref null $Any)))
  (func $_start (type $EnvCaptureStack))
  (func $_babble_run (type $EnvArgsCount) (result i32))
  (func $_babble_error_site (type $EnvArgsCount) (result i32))
  (func $_babble_result_len (type $EnvArgsCount) (result i32))
  (func $_babble_result_char (type $t4) (param $i i32) (result i32))
  (func $_babble_error_len (type $EnvArgsCount) (result i32))
  (func $_babble_error_char (type $t4) (param $i i32) (result i32))
  (func $_babble_result_js (type $t5) (result externref))
  (func $_babble_error_js (type $t5) (result externref))
)
```

## Matching default parameters need no adapting thunk (BIP025-D7)

```babble
# skip verifier-lean: outside the fragment: default arguments
def R = interface (
    def f: fn (n: int, k: int = ...): int
)
def A = record (b: int) implements R (
    def f = fn (n: int, k: int = 3): int -> (n * k + this.b)
)
def r: R = A(1)
assert(r.f(2) + r.f(2, 5) == 18)
```

```hir
;; hir -O0,-O1,-O2 fn=A.f
fn A.f (n:int, k:int=3:int) -> int {nothrow unique}
  (+:int (*:int var(n) var(k)) (get-this-field b))
```

```wat
;; wat -O1,-O2 module
(module
  (type $t1 (func (result (ref null $Any))))
  (type $t2 (func (param (ref $Object)) (param i32) (param i32) (param i32) (result i32)))
  (type $ITable_0_R (sub final $ITableBase (struct (field $m_f (ref $t2)))))
  (type $C0_A (sub final $Object (struct (field $vtable (ref $VTable)) (field $f_b i32))))
  (type $t3 (func (param i32) (result (ref $C0_A))))
  (type $t4 (func (param i32) (result i32)))
  (type $t5 (func (result externref)))
  (global $M0_state (mut i32) (i32.const 0))
  (global $M0_mod (mut (ref null $ModuleVal)) (ref.null $ModuleVal))
  (global $M0_g_R (mut (ref null $Any)) (ref.null $Any))
  (global $M0_g_A (mut (ref null $Any)) (ref.null $Any))
  (global $M0_g_r (mut (ref null $Any)) (ref.null $Any))
  (global $G_IFACE_0 (mut (ref null $IfaceVal)) (ref.null $IfaceVal))
  (global $G_IFACE_INIT_0 (mut i32) (i32.const 0))
  (global $G_VT_C0_A (mut (ref null $VTable)) (ref.null $VTable))
  (global $G_CLS_C0_A (mut (ref null $ClassVal)) (ref.null $ClassVal))
  (global $G_CLS_INIT_C0_A (mut i32) (i32.const 0))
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
  (export "_start" (func $_start))
  (export "_babble_run" (func $_babble_run))
  (export "_babble_error_site" (func $_babble_error_site))
  (export "_babble_result_len" (func $_babble_result_len))
  (export "_babble_result_char" (func $_babble_result_char))
  (export "_babble_error_len" (func $_babble_error_len))
  (export "_babble_error_char" (func $_babble_error_char))
  (export "_babble_result_js" (func $_babble_result_js))
  (export "_babble_error_js" (func $_babble_error_js))
  (func $M0_init (type $t1) (result (ref null $Any)))
  (func $C0_A$new (type $t3) (param $b i32) (result (ref $C0_A)))
  (func $C0_A$ctor_generic (type $GenericCallSig) (param $self (ref $FnBase)) (param $args (ref $AnyArr)) (param $names (ref null $AnyArr)) (result (ref null $Any)))
  (func $C0_A$equals (type $EqFnSig) (param $self (ref $Object)) (param $other (ref null $Any)) (result i32))
  (func $C0_A$same (type $EqFnSig) (param $self (ref $Object)) (param $other (ref null $Any)) (result i32))
  (func $C0_A$hashCode (type $HashFnSig) (param $self (ref $Object)) (result i32))
  (func $C0_A$toString (type $ToStrFnSig) (param $self (ref $Object)) (result (ref $String)))
  (func $C0_A$getMember (type $GetMemFnSig) (param $self (ref $Object)) (param $name (ref $String)) (result (ref null $Any)))
  (func $C0_A$setMember (type $SetMemFnSig) (param $self (ref $Object)) (param $name (ref $String)) (param $val (ref null $Any)) (result (ref null $Any)))
  (func $C0_A$op (type $OpFnSig) (param $self (ref $Object)) (param $op (ref $String)) (param $rhs (ref null $Any)) (result (ref null $Any)))
  (func $M0_fn3_f (type $t2) (param $$thisObj (ref $Object)) (param $n i32) (param $k i32) (param $$optMask i32) (result i32))
  (func $C0_bm_f (type $GenericCallSig) (param $self (ref $FnBase)) (param $args (ref $AnyArr)) (param $names (ref null $AnyArr)) (result (ref null $Any)))
  (func $_start (type $EnvCaptureStack))
  (func $_babble_run (type $EnvArgsCount) (result i32))
  (func $_babble_error_site (type $EnvArgsCount) (result i32))
  (func $_babble_result_len (type $EnvArgsCount) (result i32))
  (func $_babble_result_char (type $t4) (param $i i32) (result i32))
  (func $_babble_error_len (type $EnvArgsCount) (result i32))
  (func $_babble_error_char (type $t4) (param $i i32) (result i32))
  (func $_babble_result_js (type $t5) (result externref))
  (func $_babble_error_js (type $t5) (result externref))
)
```
