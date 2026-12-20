# WebAssembly 3.0 Intrinsics and Runtime Optimizations (`BIP073`)

References: `BIP073-I1`, `BIP073-D8`, `BIP073-D9`.

```skip
interpreter-lean: unsupported: module std/math
```

```babble
# babble preamble
def m = import("std/math")
```

## Branchless Math.round(double) (`BIP073-D8`)

```babble
def roundD = fn (x: double): long -> (m.round(x))
assert(roundD(0.0) == 0L and roundD(-0.0) == 0L and roundD(0.49999999999999994) == 0L)
assert(roundD(0.5) == 1L and roundD(-0.5) == 0L and roundD(-0.5000000000000001) == -1L)
assert(roundD(4503599627370496.0) == 4503599627370496L and roundD(m.NAN) == 0L)
assert(roundD(m.INFINITY) > 0L and roundD(m.NEG_INFINITY) < 0L)
```

```hir
;; hir -O0 fn=roundD
fn roundD (x:double) -> long {nothrow unique}
  (call-fn std/math#round$1 var(x))
```

```hir
;; hir -O1,-O2 fn=roundD
fn roundD (x:double) -> long {nothrow unique}
  (jcall Math.round var(x))
```

```wat
;; wat -O2 fn=roundD
(func $M0_fn1_roundD (type $t1) (param $x f64) (result i64)
  (local $$rndD f64)
  (local $$rndDF f64)
  local.get 0
  local.tee 1
  f64.floor
  local.tee 2
  i64.trunc_sat_f64_s
  local.get 1
  local.get 2
  f64.sub
  f64.const 0.5
  f64.ge
  i64.extend_i32_u
  i64.add
)
```

## Branchless Math.round(float) (`BIP073-D8`)

```babble
def roundF = fn (x: float): int -> (m.round(x))
assert(roundF(0.0f) == 0 and roundF(-0.0f) == 0 and roundF(0.49999997f) == 0 and roundF(0.5f) == 1)
assert(roundF(-0.5f) == 0 and roundF(-0.50000006f) == -1 and roundF(8388608.0f) == 8388608)
assert(roundF(0.0f / 0.0f) == 0 and roundF(1.0f / 0.0f) == 2147483647 and roundF(-1.0f / 0.0f) == -2147483648)
```

```hir
;; hir -O0 fn=roundF
fn roundF (x:float) -> int {nothrow unique}
  (call-fn std/math#round$0 var(x))
```

```hir
;; hir -O1,-O2 fn=roundF
fn roundF (x:float) -> int {nothrow unique}
  (jcall Math.round var(x))
```

```wat
;; wat -O2 fn=roundF
(func $M0_fn1_roundF (type $t1) (param $x f32) (result i32)
  (local $$rndF f32)
  (local $$rndFF f32)
  local.get 0
  local.tee 1
  f32.floor
  local.tee 2
  i32.trunc_sat_f32_s
  local.get 1
  local.get 2
  f32.sub
  f32.const 0.5
  f32.ge
  i32.add
)
```

## Branchless Math.abs and f64.trunc (`BIP073-D8`)

```babble
def absI = fn (x: int): int -> (m.abs(x))
def truncD = fn (x: double): double -> (m.trunc(x))
assert(absI(-42) == 42 and absI(-2147483648) == -2147483648 and m.abs(-9223372036854775808L) == -9223372036854775808L)
assert(truncD(2.9) == 2.0 and truncD(-2.9) == -2.0 and m.isNaN(truncD(m.NAN)))
assert(java.lang.Double.doubleToLongBits(truncD(-0.5)) == -9223372036854775808L)
```

```hir
;; hir -O0 fn=absI
fn absI (x:int) -> int {nothrow unique}
  (call-fn std/math#abs$0 var(x))
```

```hir
;; hir -O1,-O2 fn=absI
fn absI (x:int) -> int {nothrow unique}
  (jcall Math.abs var(x))
```

```wat
;; wat -O2 fn=absI
(func $M0_fn1_absI (type $t1) (param $x i32) (result i32)
  (local $$absI i32)
  local.get 0
  local.set 1
  i32.const 0
  local.get 1
  i32.sub
  local.get 1
  local.get 1
  i32.const 0
  i32.lt_s
  select
)
```

```wat
;; wat -O2 fn=truncD
(func $M0_fn2_truncD (type $t1) (param $x f64) (result f64)
  local.get 0
  f64.trunc
)
```

## Branchless floatToIntBits and doubleToLongBits (`BIP073-D8`)

```babble
def fbits = fn (x: float): int -> (java.lang.Float.floatToIntBits(x))
def dbits = fn (x: double): long -> (java.lang.Double.doubleToLongBits(x))
assert(fbits(0.0f / 0.0f) == 0x7fc00000 and fbits(-0.0f) == -2147483648)
assert(dbits(m.NAN) == 0x7ff8000000000000L and dbits(-0.0) == -9223372036854775808L)
```

```hir
;; hir -O0,-O1,-O2 fn=fbits
fn fbits (x:float) -> int {nothrow unique}
  (jcall Float.floatToIntBits var(x))
```

```wat
;; wat -O2 fn=fbits
(func $M0_fn1_fbits (type $t1) (param $x f32) (result i32)
  (local $$ftib f32)
  local.get 0
  local.tee 1
  i32.reinterpret_f32
  i32.const 2143289344
  local.get 1
  local.get 1
  f32.eq
  select
)
```

## Native f32 checked conversion range bounds (`BIP073-D8`)

```babble
def f2i = fn (x: float): int -> (int(x))
def f2b = fn (x: float): byte -> (byte(x))
assert(f2i(-2147483648.0f) == -2147483648 and f2i(2147483520.0f) == 2147483520)
assert(f2b(-128.0f) == byte(-128) and f2b(127.0f) == byte(127))
var threw = false
try (f2i(2147483648.0f)) catch _ (threw = true)
assert(threw)
threw = false
try (f2i(-2147483904.0f)) catch _ (threw = true)
assert(threw)
```

```hir
;; hir -O0,-O1,-O2 fn=f2i
fn f2i (x:float) -> int {pure unique}
  (convert.checked[int] var(x))
```

```wat
;; wat -O2 fn=f2i
(func $M0_fn1_f2i (type $t1) (param $x f32) (result i32)
  (local $$cv f32)
  (local $$cvF f32)
  local.get 0
  local.tee 1
  local.tee 2
  f32.const -2.1474836E9
  f32.ge
  local.get 2
  f32.const 2.1474836E9
  f32.lt
  i32.and
  i32.eqz
  if
    local.get 1
    call $box_float
    global.get $S_1
    ref.as_non_null
    i32.const 2
    call $conv_int
    drop
    unreachable
  end
  local.get 1
  i32.trunc_sat_f32_s
)
```
