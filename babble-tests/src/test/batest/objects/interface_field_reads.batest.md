# Interface field reads reach every kind of implementation

A field an interface declares is read the same way whatever kind of class implements it: a
record field, a class header field, a class body field, a `var` field or an `object` field. On
WebAssembly each such read goes through the getter of the interface field, which jumps on the
receiver's class id to a direct read of that class's struct field (BIP025-D16). An `int` or
`double` field comes back unboxed when every implementation stores it unboxed.

References: BIP025-D15, BIP025-D16, BIP022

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
;; wat -O1,-O2 module
(module
  (type $t1 (func (result (ref null $Any))))
  (type $ITable_0_Tagged (sub final $ITableBase (struct)))
  (rec
    (type $C0_Rec (sub final $Object (struct (field $vtable (ref $VTable)) (field $f_tag (ref null $String)) (field $f_n i32) (field $f_w f64))))
    (type $C1_Cls (sub final $IdObject (struct (field $vtable (ref $VTable)) (field $$ihash (mut i32)) (field $f_tag (ref null $String)) (field $f_n i32) (field $f_w f64))))
    (type $C2_Mut (sub final $IdObject (struct (field $vtable (ref $VTable)) (field $$ihash (mut i32)) (field $f_n (mut i32)) (field $f_tag (ref null $String)) (field $f_w (mut f64)) (field $$defMask (mut i32)))))
    (type $C3_object (sub final $IdObject (struct (field $vtable (ref $VTable)) (field $$ihash (mut i32)) (field $f_tag (mut (ref null $Any))) (field $f_n (mut i32)) (field $f_w (mut f64)) (field $$defMask (mut i32)))))
  )
  (type $t2 (func (param (ref null $Any)) (param i32) (param f64) (result (ref $C0_Rec))))
  (type $t3 (func (param (ref null $Any)) (result (ref $C1_Cls))))
  (type $t4 (func (param i32) (result (ref $C2_Mut))))
  (type $t5 (func (result (ref $C3_object))))
  (type $t6 (func (param (ref $Object)) (result (ref null $Any))))
  (type $t7 (func (param (ref $Object)) (result i32)))
  (type $t8 (func (param (ref $Object)) (result f64)))
  (type $t9 (func (param i32) (result i32)))
  (type $t10 (func (result externref)))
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
  (global $S_50 (mut (ref null $String)) (ref.null $String))
  (global $S_51 (mut (ref null $String)) (ref.null $String))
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
  (func $C0_Rec$new (type $t2) (param $tag (ref null $Any)) (param $n i32) (param $w f64) (result (ref $C0_Rec)))
  (func $C0_Rec$ctor_generic (type $GenericCallSig) (param $self (ref $FnBase)) (param $args (ref $AnyArr)) (param $names (ref null $AnyArr)) (result (ref null $Any)))
  (func $C0_Rec$equals (type $EqFnSig) (param $self (ref $Object)) (param $other (ref null $Any)) (result i32))
  (func $C0_Rec$same (type $EqFnSig) (param $self (ref $Object)) (param $other (ref null $Any)) (result i32))
  (func $C0_Rec$hashCode (type $HashFnSig) (param $self (ref $Object)) (result i32))
  (func $C0_Rec$toString (type $ToStrFnSig) (param $self (ref $Object)) (result (ref $String)))
  (func $C0_Rec$getMember (type $GetMemFnSig) (param $self (ref $Object)) (param $name (ref $String)) (result (ref null $Any)))
  (func $C0_Rec$setMember (type $SetMemFnSig) (param $self (ref $Object)) (param $name (ref $String)) (param $val (ref null $Any)) (result (ref null $Any)))
  (func $C0_Rec$op (type $OpFnSig) (param $self (ref $Object)) (param $op (ref $String)) (param $rhs (ref null $Any)) (result (ref null $Any)))
  (func $C1_Cls$new (type $t3) (param $tag (ref null $Any)) (result (ref $C1_Cls)))
  (func $C1_Cls$ctor_generic (type $GenericCallSig) (param $self (ref $FnBase)) (param $args (ref $AnyArr)) (param $names (ref null $AnyArr)) (result (ref null $Any)))
  (func $C1_Cls$equals (type $EqFnSig) (param $self (ref $Object)) (param $other (ref null $Any)) (result i32))
  (func $C1_Cls$hashCode (type $HashFnSig) (param $self (ref $Object)) (result i32))
  (func $C1_Cls$toString (type $ToStrFnSig) (param $self (ref $Object)) (result (ref $String)))
  (func $C1_Cls$getMember (type $GetMemFnSig) (param $self (ref $Object)) (param $name (ref $String)) (result (ref null $Any)))
  (func $C1_Cls$setMember (type $SetMemFnSig) (param $self (ref $Object)) (param $name (ref $String)) (param $val (ref null $Any)) (result (ref null $Any)))
  (func $C1_Cls$op (type $OpFnSig) (param $self (ref $Object)) (param $op (ref $String)) (param $rhs (ref null $Any)) (result (ref null $Any)))
  (func $C2_Mut$new (type $t4) (param $n i32) (result (ref $C2_Mut)))
  (func $C2_Mut$ctor_generic (type $GenericCallSig) (param $self (ref $FnBase)) (param $args (ref $AnyArr)) (param $names (ref null $AnyArr)) (result (ref null $Any)))
  (func $C2_Mut$equals (type $EqFnSig) (param $self (ref $Object)) (param $other (ref null $Any)) (result i32))
  (func $C2_Mut$hashCode (type $HashFnSig) (param $self (ref $Object)) (result i32))
  (func $C2_Mut$toString (type $ToStrFnSig) (param $self (ref $Object)) (result (ref $String)))
  (func $C2_Mut$getMember (type $GetMemFnSig) (param $self (ref $Object)) (param $name (ref $String)) (result (ref null $Any)))
  (func $C2_Mut$setMember (type $SetMemFnSig) (param $self (ref $Object)) (param $name (ref $String)) (param $val (ref null $Any)) (result (ref null $Any)))
  (func $C2_Mut$op (type $OpFnSig) (param $self (ref $Object)) (param $op (ref $String)) (param $rhs (ref null $Any)) (result (ref null $Any)))
  (func $C3_object$new (type $t5) (result (ref $C3_object)))
  (func $C3_object$ctor_generic (type $GenericCallSig) (param $self (ref $FnBase)) (param $args (ref $AnyArr)) (param $names (ref null $AnyArr)) (result (ref null $Any)))
  (func $C3_object$equals (type $EqFnSig) (param $self (ref $Object)) (param $other (ref null $Any)) (result i32))
  (func $C3_object$hashCode (type $HashFnSig) (param $self (ref $Object)) (result i32))
  (func $C3_object$toString (type $ToStrFnSig) (param $self (ref $Object)) (result (ref $String)))
  (func $C3_object$getMember (type $GetMemFnSig) (param $self (ref $Object)) (param $name (ref $String)) (result (ref null $Any)))
  (func $C3_object$setMember (type $SetMemFnSig) (param $self (ref $Object)) (param $name (ref $String)) (param $val (ref null $Any)) (result (ref null $Any)))
  (func $C3_object$op (type $OpFnSig) (param $self (ref $Object)) (param $op (ref $String)) (param $rhs (ref null $Any)) (result (ref null $Any)))
  (func $M0_fn6_show (type $t11) (param $t (ref null $Any)) (result (ref null $Any)))
  (func $M0_fn6_show$generic (type $GenericCallSig) (param $self (ref $FnBase)) (param $args (ref $AnyArr)) (param $names (ref null $AnyArr)) (result (ref null $Any)))
  (func $get_I0_Tagged_tag (type $t6) (param $$recv (ref $Object)) (result (ref null $Any)))
  (func $get_I0_Tagged_n_int (type $t7) (param $$recv (ref $Object)) (result i32))
  (func $get_I0_Tagged_w_double (type $t8) (param $$recv (ref $Object)) (result f64))
  (func $_start (type $EnvCaptureStack))
  (func $_babble_run (type $EnvArgsCount) (result i32))
  (func $_babble_error_site (type $EnvArgsCount) (result i32))
  (func $_babble_result_len (type $EnvArgsCount) (result i32))
  (func $_babble_result_char (type $t9) (param $i i32) (result i32))
  (func $_babble_error_len (type $EnvArgsCount) (result i32))
  (func $_babble_error_char (type $t9) (param $i i32) (result i32))
  (func $_babble_result_js (type $t10) (result externref))
  (func $_babble_error_js (type $t10) (result externref))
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
