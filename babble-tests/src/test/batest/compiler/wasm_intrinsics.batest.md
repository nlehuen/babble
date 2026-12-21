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
# skip babblebabble: uses Java classes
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
(func $M0_fn2_truncD (type $EnvF64Unary) (param $x f64) (result f64)
  local.get 0
  f64.trunc
)
```

## Branchless floatToIntBits and doubleToLongBits (`BIP073-D8`)

```babble
# skip babblebabble: uses Java classes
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

## Hoisted unboxed for-over-array for byte and ref arrays (`BIP073-D1`)

```babble
def sumBytes = fn (a: array of byte): int -> (
    var s = 0
    for b in a do (s += int(b))
    s
)
assert(sumBytes((array of byte).of(byte(1), byte(-2), byte(10))) == 9)
```

```hir
;; hir -O0,-O1,-O2 fn=sumBytes
fn sumBytes (a:obj) -> int {nothrow unique}
  (def s 0:int)
  (for b in var(a)
    (block
      (set s += (proven-convert[int] var(b)))))
  var(s)
```

```wat
;; wat -O2 fn=sumBytes
(func $M0_fn1_sumBytes (type $t1) (param $a (ref null $ByteArray)) (result i32)
  (local $v_s i32)
  (local $$forSrc (ref null $Any))
  (local $$forIdx i32)
  (local $$forLen i32)
  (local $$forArr (ref $I8Arr))
  (local $v_b i32)
  i32.const 0
  local.set 1
  local.get 0
  local.tee 2
  ref.is_null
  if
    global.get $S_1
    ref.as_non_null
    i32.const 4
    call $throw_msg
    unreachable
  end
  block
    local.get 2
    ref.cast (ref $ByteArray)
    struct.get $ByteArray 2
    local.tee 5
    array.len
    local.set 4
    i32.const 0
    local.set 3
    loop
      local.get 3
      local.get 4
      i32.lt_s
      if
        block
          local.get 5
          local.get 3
          array.get_s $I8Arr
          local.set 6
          local.get 1
          local.get 6
          i32.add
          local.set 1
        end
        local.get 3
        i32.const 1
        i32.add
        local.set 3
        br 1
      end
    end
  end
  local.get 1
)
```

## Forward-overlapping LZ77 self-copy at dist 1, 2, 3, and len-1 (`BIP073-D2`)

```babble
def rep = fn (d: int, n: int): array of byte -> (
    def a = array of byte (d + n)
    for k in 0..<d do (a.set(k, byte(65 + k)))
    var i = 0
    while i < n do (a.set(d + i, a.get(i)); i += 1)
    a
)
def r1 = rep(1, 10)
def r3 = rep(3, 10)
def r9 = rep(9, 10)
assert(r1.get(10) == 65 and r3.get(12) == 65 and r3.get(11) == 67 and r9.get(18) == 65)
```

```hir
;; hir -O0 fn=rep
fn rep (d:int, n:int) -> obj {pure unique}
  (def a (array-new SIZE (+:int var(d) var(n))))
  (for-range k ..< 0:int var(d)
    (block
      (array-op SET var(a) var(k) (convert.checked[byte] (+:int 65:int var(k))))))
  (def i 0:int)
  (while (<:bool var(i) var(n))
    (block
      (array-op SET var(a) (+:int var(d) var(i)) (array-op GET var(a) var(i)))
      (set i += 1:int)))
  var(a)
```

```hir
;; hir -O1 fn=rep
fn rep (d:int, n:int) -> obj {pure unique}
  (def a (array-new SIZE (+:int var(d) var(n))))
  (for-range k ..< 0:int var(d)
    (block
      (array-op SET var(a) var(k) (convert.checked[byte] (+:int var(k) 65:int)))))
  (def i 0:int)
  (while (<:bool var(i) var(n))
    (block
      (array-op SET var(a) (+:int var(d) var(i)) (array-op GET var(a) var(i)))
      (set i += 1:int)))
  var(a)
```

```hir
;; hir -O2 fn=rep
fn rep (d:int, n:int) -> obj {pure unique}
  (def a (array-new SIZE (+:int var(d) var(n))))
  (for-range k ..< 0:int var(d)
    (block
      (array-op SET var(a) var(k) (convert.checked[byte] (+:int var(k) 65:int)))))
  (array-op COPY var(a) var(d) var(a) 0:int var(n))
  var(a)
```

## Unboxed array structural ops and ArrayCreate.FROM range/copy (`BIP073-D1`)

```babble
def arrEq = fn (x: array of int, y: array of int): bool -> (x.equals(y))
def a = array of int (from: (0..8).step(2).reversed())
def b = array of int (from: a)
assert(arrEq(a, b) and a.hashCode() == b.hashCode() and a.toString() == "[8, 6, 4, 2, 0]")
assert((6.0 in a) and not (5 in a))
def d = array.of(m.NAN, -0.0)
assert(d == array of double (from: d) and d != array.of(m.NAN, 0.0))
```

```hir
;; hir -O0,-O1,-O2 fn=arrEq
fn arrEq (x:obj, y:obj) -> bool {nothrow unique}
  (array-op EQUALS var(x) var(y))
```

```wat
;; wat -O2 fn=arrEq
(func $M0_fn1_arrEq (type $t1) (param $x (ref null $IntArray)) (param $y (ref null $IntArray)) (result i32)
  (local $$aeqA (ref null $Any))
  (local $$aeqB (ref null $Any))
  local.get 0
  local.set 2
  local.get 1
  local.set 3
  local.get 2
  local.get 3
  ref.eq
  if (result i32)
    i32.const 1
  else
    local.get 2
    ref.test (ref $ArrayBase)
    local.get 3
    ref.test (ref $ArrayBase)
    i32.and
    if (result i32)
      local.get 2
      ref.cast (ref $ArrayBase)
      local.get 3
      ref.cast (ref $ArrayBase)
      call $arr_deep_equals
    else
      i32.const 0
    end
  end
)
```

## Static string equality, inline `is string`, and direct unboxed `as int` (`BIP073-D4`, `BIP073-D7`)

```babble
def strEqAndCheck = fn (a: string, b: string, x: any?): bool -> (
    (a == b) and (x is string)
)
def unboxAsInt = fn (x: any?): int -> (x as int)
assert(strEqAndCheck("ab", "a" + "b", "hi") and not strEqAndCheck("a", "b", 1))
assert(unboxAsInt(byte(7)) == 7 and unboxAsInt(42) == 42)
```

```hir
;; hir -O0,-O1,-O2 fn=strEqAndCheck
fn strEqAndCheck (a:obj, b:obj, x:obj) -> bool {nothrow unique}
  (and (==:bool var(a) var(b)) (is var(x) string))
```

```wat
;; wat -O2 fn=strEqAndCheck
(func $M0_fn1_strEqAndCheck (type $t1) (param $a (ref null $String)) (param $b (ref null $String)) (param $x (ref null $Any)) (result i32)
  (local $$isVal (ref null $Any))
  local.get 0
  ref.as_non_null
  local.get 1
  ref.as_non_null
  call $str_eq
  if (result i32)
    local.get 2
    local.set 3
    local.get 3
    ref.test (ref $String)
  else
    i32.const 0
  end
)
```

```wat
;; wat -O2 fn=unboxAsInt
(func $M0_fn2_unboxAsInt (type $t1) (param $x (ref null $Any)) (result i32)
  (local $$asTmp (ref null $Any))
  (local $$asRank i32)
  local.get 0
  local.set 1
  local.get 1
  call $num_rank
  local.tee 2
  i32.const 0
  i32.ge_s
  local.get 2
  i32.const 2
  i32.le_s
  i32.and
  i32.eqz
  if
    global.get $S_1
    ref.as_non_null
    local.get 1
    call $describe_type
    call $str_concat
    i32.const 1
    call $throw_msg
    unreachable
  end
  local.get 1
  i32.const 5
  call $unbox_int
)
```
