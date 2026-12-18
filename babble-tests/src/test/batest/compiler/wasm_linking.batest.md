# WebAssembly 3.0 module linking and host exports

References: BIP025-I5, BIP025-D3, BIP025-I4

## Each linked module gets an init guard and its functions a generic entry (BIP025-D3)

The closed-world linker gives every module a `$M<n>_state` guard (0 uninit, 1 initing, 2 done),
a `$M<n>_mod` module value and a `$M<n>_init` function; the entry module's init runs from
`_start` and initializes `lib.ba` once through its guard. Each function is labelled
`$M<module>_fn<id>_<name>`, with a `$generic` entry for first-class calls.

```babble
# babble module=lib.ba
export def twice = fn (x: int): int -> (x * 2)
```

```babble
# skip interpreter-lean: stuck: No such name: import
def lib = import("lib.ba")
def n = 21
println(lib.twice(n))
```

```stdout
42
```

```hir
;; hir -O0,-O1,-O2 fn=twice in=lib.ba
fn twice (x:int) -> int {nothrow unique}
  (*:int var(x) 2:int)
```

```wat
;; wat -O1,-O2 module
(module
  (type $t1 (func (result (ref null $Any))))
  (type $t2 (func (param i32) (result i32)))
  (type $t3 (func (result externref)))
  (global $M0_state (mut i32) (i32.const 0))
  (global $M0_mod (mut (ref null $ModuleVal)) (ref.null $ModuleVal))
  (global $M0_g_lib (mut (ref null $Any)) (ref.null $Any))
  (global $M0_g_n (mut (ref null $Any)) (ref.null $Any))
  (global $M1_state (mut i32) (i32.const 0))
  (global $M1_mod (mut (ref null $ModuleVal)) (ref.null $ModuleVal))
  (global $M1_g_twice (mut (ref null $Any)) (ref.null $Any))
  (global $G_M1_fn1_twice (mut (ref null $FnBase)) (ref.null $FnBase))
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
  (func $M0_init (type $t1) (result (ref null $Any)))
  (func $M1_init (type $t1) (result (ref null $Any)))
  (func $M1_fn1_twice (type $t2) (param $x i32) (result i32))
  (func $M1_fn1_twice$generic (type $GenericCallSig) (param $self (ref $FnBase)) (param $args (ref $AnyArr)) (param $names (ref null $AnyArr)) (result (ref null $Any)))
  (func $_start (type $EnvCaptureStack))
  (func $_babble_run (type $EnvArgsCount) (result i32))
  (func $_babble_error_site (type $EnvArgsCount) (result i32))
  (func $_babble_result_len (type $EnvArgsCount) (result i32))
  (func $_babble_result_char (type $t2) (param $i i32) (result i32))
  (func $_babble_error_len (type $EnvArgsCount) (result i32))
  (func $_babble_error_char (type $t2) (param $i i32) (result i32))
  (func $_babble_result_js (type $t3) (result externref))
  (func $_babble_error_js (type $t3) (result externref))
)
```

```wat
;; wat -O1,-O2 top-level
(func $M0_init (type $t1) (result (ref null $Any))
    (local $$modExp (ref null $AnyArr))
    (local $$modRes (ref null $Any))
    (local $$modExn exnref)
    (local $$defTmp (ref null $Any))
    (local $$defTmp (ref null $Any))
    (local $$printTo (ref null $Any))
    (local $$pval (ref null $Any))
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
    global.get $G_UNDEFINED
    global.set $M0_g_lib
    global.get $G_UNDEFINED
    global.set $M0_g_n
    block
      block (result exnref)
        try_table (catch_all_ref 0)
          call $M1_init
          drop
          global.get $M1_mod
          ref.as_non_null
          local.tee 3
          global.set $M0_g_lib
          local.get 3
          drop
          i32.const 21
          call $box_int
          local.tee 4
          global.set $M0_g_n
          local.get 4
          drop
          ref.null $Any
          local.set 5
          i32.const 42
          call $box_int
          local.set 6
          local.get 6
          array.new_fixed $AnyArr 1
          local.get 5
          i32.const 1
          i32.const 3
          call $print_values
          ref.null $Any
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

## The entry module exports its scalar functions to the host (BIP025-I4)

A top-level `export def` function of the entry module whose parameters and result are all scalars becomes a WebAssembly export with its unboxed signature, so the host or another Wasm module links to it directly. A `string` parameter or result, an optional parameter, a function that is not exported, and a name the loader already exports (`_start`) stay internal.

```babble
# skip interpreter-lean: unsupported: 'export'
export def scale = fn (x: double, k: int): double -> (x * k)
export def pos = fn (n: long): bool -> (n > 0)
export def str = fn (s: string): string -> (s)
export def opt = fn (x: int, t: int = 7): int -> (x + t)
export def _start = fn (): int -> (1)
def hide = fn (x: int): int -> (x * 2)
assert(scale(1.5, 2) == 3.0 and pos(long(3)) and str("a") == "a")
assert(opt(1) + hide(2) + _start() == 13)
```

```hir
;; hir -O0,-O1,-O2 fn=scale
fn scale (x:double, k:int) -> double {nothrow unique}
  (*:double var(x) (convert[double] var(k)))
```

```wat
;; wat -O1,-O2 module
(module
  (type $t1 (func (result (ref null $Any))))
  (type $t2 (func (param f64) (param i32) (result f64)))
  (type $t3 (func (param i64) (result i32)))
  (type $t4 (func (param i32) (result i32)))
  (type $t5 (func (result externref)))
  (global $M0_state (mut i32) (i32.const 0))
  (global $M0_mod (mut (ref null $ModuleVal)) (ref.null $ModuleVal))
  (global $M0_g_scale (mut (ref null $Any)) (ref.null $Any))
  (global $M0_g_pos (mut (ref null $Any)) (ref.null $Any))
  (global $M0_g_str (mut (ref null $Any)) (ref.null $Any))
  (global $M0_g_opt (mut (ref null $Any)) (ref.null $Any))
  (global $M0_g__start (mut (ref null $Any)) (ref.null $Any))
  (global $M0_g_hide (mut (ref null $Any)) (ref.null $Any))
  (global $G_M0_fn1_scale (mut (ref null $FnBase)) (ref.null $FnBase))
  (global $S_1 (mut (ref null $String)) (ref.null $String))
  (global $G_M0_fn2_pos (mut (ref null $FnBase)) (ref.null $FnBase))
  (global $S_2 (mut (ref null $String)) (ref.null $String))
  (global $G_M0_fn3_str (mut (ref null $FnBase)) (ref.null $FnBase))
  (global $S_3 (mut (ref null $String)) (ref.null $String))
  (global $G_M0_fn4_opt (mut (ref null $FnBase)) (ref.null $FnBase))
  (global $S_4 (mut (ref null $String)) (ref.null $String))
  (global $G_M0_fn5__start (mut (ref null $FnBase)) (ref.null $FnBase))
  (global $S_5 (mut (ref null $String)) (ref.null $String))
  (global $G_M0_fn6_hide (mut (ref null $FnBase)) (ref.null $FnBase))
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
  (export "scale" (func $M0_fn1_scale))
  (export "pos" (func $M0_fn2_pos))
  (func $M0_init (type $t1) (result (ref null $Any)))
  (func $M0_fn1_scale (type $t2) (param $x f64) (param $k i32) (result f64))
  (func $M0_fn1_scale$generic (type $GenericCallSig) (param $self (ref $FnBase)) (param $args (ref $AnyArr)) (param $names (ref null $AnyArr)) (result (ref null $Any)))
  (func $M0_fn2_pos (type $t3) (param $n i64) (result i32))
  (func $M0_fn2_pos$generic (type $GenericCallSig) (param $self (ref $FnBase)) (param $args (ref $AnyArr)) (param $names (ref null $AnyArr)) (result (ref null $Any)))
  (func $M0_fn3_str (type $t6) (param $s (ref null $Any)) (result (ref null $Any)))
  (func $M0_fn3_str$generic (type $GenericCallSig) (param $self (ref $FnBase)) (param $args (ref $AnyArr)) (param $names (ref null $AnyArr)) (result (ref null $Any)))
  (func $M0_fn4_opt (type $t7) (param $x i32) (param $t i32) (param $$optMask i32) (result i32))
  (func $M0_fn4_opt$generic (type $GenericCallSig) (param $self (ref $FnBase)) (param $args (ref $AnyArr)) (param $names (ref null $AnyArr)) (result (ref null $Any)))
  (func $M0_fn5__start (type $EnvArgsCount) (result i32))
  (func $M0_fn5__start$generic (type $GenericCallSig) (param $self (ref $FnBase)) (param $args (ref $AnyArr)) (param $names (ref null $AnyArr)) (result (ref null $Any)))
  (func $M0_fn6_hide (type $t4) (param $x i32) (result i32))
  (func $M0_fn6_hide$generic (type $GenericCallSig) (param $self (ref $FnBase)) (param $args (ref $AnyArr)) (param $names (ref null $AnyArr)) (result (ref null $Any)))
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
