# Interface field reads reach every kind of implementation

A field an interface declares is read the same way whatever kind of class implements it: a
record field, a class header field, a class body field, a `var` field or an `object` field. On
WebAssembly each such read goes through the getter of the interface field, which jumps on the
receiver's class id to a direct read of that class's struct field (BIP025-D16). An `int` or
`double` field comes back unboxed when every implementation stores it unboxed, and the `string`
field as a `$String`, so the read site needs no cast (BIP071-D13).

References: BIP025-D15, BIP025-D16, BIP071-D13, BIP022

```babble
# babble preamble
def Tagged = interface (
    def tag: string
    def n: int
    def w: double
)
def Rec = record (tag: string, n: int, w: double) implements Tagged
def Cls = class (def tag: string) implements Tagged (
    def n: int = 7
    def w: double = 0.5
)
def Mut = class (var n: int) implements Tagged (
    def tag = "mut"
    var w: double = 1.5
)
def one = object implements Tagged (
    def tag = "one"
    def n = 1
    def w = 2.0
)
def show = fn (t: Tagged): string -> (t.tag + t.n + ":" + t.w)
```

## One read site reaches a record, a class and an object

```babble
assert(show(Rec("r", 2, 0.25)) == "r2:0.25")
assert(show(Cls("c")) == "c7:0.5")
assert(show(one) == "one1:2.0")
```

```wat
;; wat -O1,-O2 fn=get_I0_Tagged_tag
(func $get_I0_Tagged_tag (type $t1) (param $$recv (ref $Object)) (result (ref null $String))
  block
    block
      block
        block
          block
            local.get 0
            struct.get $Object 0
            struct.get $VTable 0
            br_table 0 1 2 3 4
          end
          local.get 0
          ref.cast (ref $C0_Rec)
          struct.get $C0_Rec 1
          return
        end
        local.get 0
        ref.cast (ref $C1_Cls)
        struct.get $C1_Cls 2
        return
      end
      local.get 0
      ref.cast (ref $C2_Mut)
      struct.get $C2_Mut 3
      return
    end
    local.get 0
    ref.cast (ref $C3_object)
    struct.get $C3_object 2
    return
  end
  local.get 0
  global.get $S_1
  ref.as_non_null
  local.get 0
  struct.get $Object 0
  struct.get $VTable 9
  ref.as_non_null
  call_ref $GetMemFnSig
  ref.cast (ref null $String)
)
```

```wat
;; wat -O1,-O2 fn=show
(func $M0_fn6_show (type $t1) (param $t (ref null $Object)) (result (ref null $Any))
  (local $$selRecv0 (ref null $Any))
  (local $$selRecv1 (ref null $Any))
  (local $$selRecv2 (ref null $Any))
  local.get 0
  local.tee 1
  ref.is_null
  if
    global.get $S_1
    ref.as_non_null
    i32.const 20
    call $throw_msg
    unreachable
  end
  local.get 1
  ref.cast (ref $Object)
  call $get_I0_Tagged_tag
  ref.as_non_null
  local.get 0
  local.tee 2
  ref.is_null
  if
    global.get $S_2
    ref.as_non_null
    i32.const 20
    call $throw_msg
    unreachable
  end
  local.get 2
  ref.cast (ref $Object)
  call $get_I0_Tagged_n_int
  call $box_int
  call $format
  call $str_concat
  global.get $S_3
  ref.as_non_null
  call $format
  call $str_concat
  local.get 0
  local.tee 3
  ref.is_null
  if
    global.get $S_4
    ref.as_non_null
    i32.const 20
    call $throw_msg
    unreachable
  end
  local.get 3
  ref.cast (ref $Object)
  call $get_I0_Tagged_w_double
  call $box_double
  call $format
  call $str_concat
)
```

```wat
;; wat -O1,-O2 module
(module
  (type $t1 (func (result (ref null $Any))))
  (type $ITable_0_Tagged (sub final $ITableBase (struct)))
  (rec
    (type $C0_Rec (sub final $Object (struct (field $vtable (ref $VTable)) (field $f_tag (ref null $String)) (field $f_n i32) (field $f_w f64))))
    (type $C1_Cls (sub final $IdObject (struct (field $vtable (ref $VTable)) (field $$ihash (mut i32)) (field $f_tag (ref null $String)) (field $f_n i32) (field $f_w f64))))
    (type $C2_Mut (sub final $IdObject (struct (field $vtable (ref $VTable)) (field $$ihash (mut i32)) (field $f_n (mut i32)) (field $f_tag (ref null $String)) (field $f_w (mut f64)) (field $$defMask (mut i32)))))
    (type $C3_object (sub final $IdObject (struct (field $vtable (ref $VTable)) (field $$ihash (mut i32)) (field $f_tag (ref null $String)) (field $f_n i32) (field $f_w f64))))
  )
  (type $t2 (func (param (ref null $Any)) (param i32) (param f64) (result (ref $C0_Rec))))
  (type $t3 (func (param (ref null $Any)) (result (ref $C1_Cls))))
  (type $t4 (func (param i32) (result (ref $C2_Mut))))
  (type $t5 (func (result (ref $C3_object))))
  (type $t6 (func (param (ref null $Object)) (result (ref null $Any))))
  (type $t7 (func (param (ref $Object)) (result (ref null $String))))
  (type $t8 (func (param (ref $Object)) (result i32)))
  (type $t9 (func (param (ref $Object)) (result f64)))
  (type $t10 (func (param i32) (result i32)))
  (type $t11 (func (result externref)))
  (global $M0_state (mut i32) (i32.const 0))
  (global $M0_mod (mut (ref null $ModuleVal)) (ref.null $ModuleVal))
  (global $M0_g_Tagged (mut (ref null $Any)) (ref.null $Any))
  (global $M0_g_Rec (mut (ref null $Any)) (ref.null $Any))
  (global $M0_g_Cls (mut (ref null $Any)) (ref.null $Any))
  (global $M0_g_Mut (mut (ref null $Any)) (ref.null $Any))
  (global $M0_g_one (mut (ref null $Any)) (ref.null $Any))
  (global $M0_g_show (mut (ref null $Any)) (ref.null $Any))
  (global $G_IFACE_0 (mut (ref null $IfaceVal)) (ref.null $IfaceVal))
  (global $G_IFACE_INIT_0 (mut i32) (i32.const 0))
  (global $G_VT_C0_Rec (mut (ref null $VTable)) (ref.null $VTable))
  (global $G_CLS_C0_Rec (mut (ref null $ClassVal)) (ref.null $ClassVal))
  (global $G_CLS_INIT_C0_Rec (mut i32) (i32.const 0))
  (global $G_VT_C1_Cls (mut (ref null $VTable)) (ref.null $VTable))
  (global $G_CLS_C1_Cls (mut (ref null $ClassVal)) (ref.null $ClassVal))
  (global $G_CLS_INIT_C1_Cls (mut i32) (i32.const 0))
  (global $G_VT_C2_Mut (mut (ref null $VTable)) (ref.null $VTable))
  (global $G_CLS_C2_Mut (mut (ref null $ClassVal)) (ref.null $ClassVal))
  (global $G_CLS_INIT_C2_Mut (mut i32) (i32.const 0))
  (global $G_VT_C3_object (mut (ref null $VTable)) (ref.null $VTable))
  (global $G_CLS_C3_object (mut (ref null $ClassVal)) (ref.null $ClassVal))
  (global $G_CLS_INIT_C3_object (mut i32) (i32.const 0))
  (global $G_M0_fn6_show (mut (ref null $FnBase)) (ref.null $FnBase))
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
  (global $S_24 (mut (ref null $String)) (ref.null $String))
  (global $S_25 (mut (ref null $String)) (ref.null $String))
  (global $S_26 (mut (ref null $String)) (ref.null $String))
  (global $S_27 (mut (ref null $String)) (ref.null $String))
  (global $S_28 (mut (ref null $String)) (ref.null $String))
  (global $S_29 (mut (ref null $String)) (ref.null $String))
  (global $S_30 (mut (ref null $String)) (ref.null $String))
  (global $S_31 (mut (ref null $String)) (ref.null $String))
  (global $S_32 (mut (ref null $String)) (ref.null $String))
  (global $S_33 (mut (ref null $String)) (ref.null $String))
  (global $S_34 (mut (ref null $String)) (ref.null $String))
  (global $S_35 (mut (ref null $String)) (ref.null $String))
  (global $S_36 (mut (ref null $String)) (ref.null $String))
  (global $S_37 (mut (ref null $String)) (ref.null $String))
  (global $S_38 (mut (ref null $String)) (ref.null $String))
  (global $S_39 (mut (ref null $String)) (ref.null $String))
  (global $S_40 (mut (ref null $String)) (ref.null $String))
  (global $S_41 (mut (ref null $String)) (ref.null $String))
  (global $S_42 (mut (ref null $String)) (ref.null $String))
  (global $S_43 (mut (ref null $String)) (ref.null $String))
  (global $S_44 (mut (ref null $String)) (ref.null $String))
  (global $S_45 (mut (ref null $String)) (ref.null $String))
  (global $S_46 (mut (ref null $String)) (ref.null $String))
  (global $S_47 (mut (ref null $String)) (ref.null $String))
  (global $S_48 (mut (ref null $String)) (ref.null $String))
  (global $S_49 (mut (ref null $String)) (ref.null $String))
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
  (func $C0_Rec$new (param $tag (ref null $Any)) (param $n i32) (param $w f64) (result (ref $C0_Rec)))
  (func $C0_Rec$ctor_generic (param $self (ref $FnBase)) (param $args (ref $AnyArr)) (param $names (ref null $AnyArr)) (result (ref null $Any)))
  (func $C0_Rec$equals (param $self (ref $Object)) (param $other (ref null $Any)) (result i32))
  (func $C0_Rec$same (param $self (ref $Object)) (param $other (ref null $Any)) (result i32))
  (func $C0_Rec$hashCode (param $self (ref $Object)) (result i32))
  (func $C0_Rec$toString (param $self (ref $Object)) (result (ref $String)))
  (func $C0_Rec$getMember (param $self (ref $Object)) (param $name (ref $String)) (result (ref null $Any)))
  (func $C0_Rec$setMember (param $self (ref $Object)) (param $name (ref $String)) (param $val (ref null $Any)) (result (ref null $Any)))
  (func $C0_Rec$op (param $self (ref $Object)) (param $op (ref $String)) (param $rhs (ref null $Any)) (result (ref null $Any)))
  (func $C1_Cls$new (param $tag (ref null $Any)) (result (ref $C1_Cls)))
  (func $C1_Cls$ctor_generic (param $self (ref $FnBase)) (param $args (ref $AnyArr)) (param $names (ref null $AnyArr)) (result (ref null $Any)))
  (func $C1_Cls$equals (param $self (ref $Object)) (param $other (ref null $Any)) (result i32))
  (func $C1_Cls$hashCode (param $self (ref $Object)) (result i32))
  (func $C1_Cls$toString (param $self (ref $Object)) (result (ref $String)))
  (func $C1_Cls$getMember (param $self (ref $Object)) (param $name (ref $String)) (result (ref null $Any)))
  (func $C1_Cls$setMember (param $self (ref $Object)) (param $name (ref $String)) (param $val (ref null $Any)) (result (ref null $Any)))
  (func $C1_Cls$op (param $self (ref $Object)) (param $op (ref $String)) (param $rhs (ref null $Any)) (result (ref null $Any)))
  (func $C2_Mut$new (param $n i32) (result (ref $C2_Mut)))
  (func $C2_Mut$ctor_generic (param $self (ref $FnBase)) (param $args (ref $AnyArr)) (param $names (ref null $AnyArr)) (result (ref null $Any)))
  (func $C2_Mut$equals (param $self (ref $Object)) (param $other (ref null $Any)) (result i32))
  (func $C2_Mut$hashCode (param $self (ref $Object)) (result i32))
  (func $C2_Mut$toString (param $self (ref $Object)) (result (ref $String)))
  (func $C2_Mut$getMember (param $self (ref $Object)) (param $name (ref $String)) (result (ref null $Any)))
  (func $C2_Mut$setMember (param $self (ref $Object)) (param $name (ref $String)) (param $val (ref null $Any)) (result (ref null $Any)))
  (func $C2_Mut$op (param $self (ref $Object)) (param $op (ref $String)) (param $rhs (ref null $Any)) (result (ref null $Any)))
  (func $C3_object$new (result (ref $C3_object)))
  (func $C3_object$ctor_generic (param $self (ref $FnBase)) (param $args (ref $AnyArr)) (param $names (ref null $AnyArr)) (result (ref null $Any)))
  (func $C3_object$equals (param $self (ref $Object)) (param $other (ref null $Any)) (result i32))
  (func $C3_object$hashCode (param $self (ref $Object)) (result i32))
  (func $C3_object$toString (param $self (ref $Object)) (result (ref $String)))
  (func $C3_object$getMember (param $self (ref $Object)) (param $name (ref $String)) (result (ref null $Any)))
  (func $C3_object$setMember (param $self (ref $Object)) (param $name (ref $String)) (param $val (ref null $Any)) (result (ref null $Any)))
  (func $C3_object$op (param $self (ref $Object)) (param $op (ref $String)) (param $rhs (ref null $Any)) (result (ref null $Any)))
  (func $M0_fn6_show (param $t (ref null $Object)) (result (ref null $Any)))
  (func $M0_fn6_show$generic (param $self (ref $FnBase)) (param $args (ref $AnyArr)) (param $names (ref null $AnyArr)) (result (ref null $Any)))
  (func $get_I0_Tagged_tag (param $$recv (ref $Object)) (result (ref null $String)))
  (func $get_I0_Tagged_n_int (param $$recv (ref $Object)) (result i32))
  (func $get_I0_Tagged_w_double (param $$recv (ref $Object)) (result f64))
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

## A var field is read at its current value

```babble
def m = Mut(4)
assert(show(m) == "mut4:1.5")
m.n = 5
m.w = 2.5
assert(show(m) == "mut5:2.5")
```

## A loop sums an int field across implementations

```babble
# skip interpreter-lean: unsupported: 'array'
def sum = fn (ts: array of Tagged): int -> (
    var s = 0
    for t in ts do (s = s + t.n)
    s
)
assert(sum(array.of(Rec("a", 1, 0.0), Cls("b"), one, Mut(6))) == 15)
```

## A safe read of a nullable interface value

```babble
# skip verifier-lean: outside the fragment: comparison with null
def tagOf = fn (t: Tagged?): string? -> (t?.tag)
assert(tagOf(null) == null)
assert(tagOf(one) == "one")
```

## A class declared inside a function is read on every evaluation

```babble
def tagged = fn (k: int): Tagged -> (
    def Local = class (def n: int) implements Tagged (
        def tag = "local" + k
        def w = 0.0
    )
    Local(k * 2)
)
assert(show(tagged(1)) == "local12:0.0" and tagged(3).n == 6)
```

## Error: Member used before definition: n

The constructor of `Early` passes `this` out before `n` is defined.

```babble
def peek = fn (t: Tagged): int -> (t.n)
def Early = class () implements Tagged (
    def tag = "early"
    def m: int = peek(this)
    def n: int = 5
    def w = 0.0
)
Early()
```

```error
Member used before definition: n
```
