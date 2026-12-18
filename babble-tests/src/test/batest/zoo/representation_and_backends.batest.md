# BIP045 zoo: Enclosure 9 — Representation, Lowering & Backend Optimizations

[← Enclosure 8 — E-Graph Pipeline & Algebraic Loop Rewrites (`-O2`)](pipeline_rewrites.batest.md) · [BIP045](../../../../../docs/design/05-reference/bip045_the-optimization-zoo.md) · [Feeding Time — How the Animals Cooperate →](showcases.batest.md)

The exhibits of [BIP045](../../../../../docs/design/05-reference/bip045_the-optimization-zoo.md) §11 (`BIP045-I1`), which describes them and links here: each case is an exhibit's Before program, and its `babble equivalent` block (`BIP029-D12`) is the After program, which must compile to the same canonical HIR at `-O2`. Representation exhibits pin their transformation with `hir` or `wat` goldens instead, and run their After program in a case of its own. `OptimizationZooTestCase` checks that the document links every exhibit to its case, and checks what only Java can observe (AOT cross-module inlining, JVM bytecode).

<a id="Z9.1"></a>

## Z9.1 — Unboxed Primitive Lowering & Single Typed JVM Entry Points

Exhibit [Z9.1](../../../../../docs/design/05-reference/bip045_the-optimization-zoo.md#Z9.1) of BIP045.

```babble
# Written with static scalar types:
def lerp = fn (a: double, b: double, t: double): double -> (
    a + (b - a) * t
)
def mid = lerp(1.0, 5.0, 0.5)
```

```babble
# babble equivalent top-level
def lerp = fn (a: double, b: double, t: double): double -> (
    a + (b - a) * t
)

# Executes directly on raw unboxed doubles from call site to return:
# zero Double wrapper allocation, zero Object[] argument array, zero runtime type check
def mid = lerp(1.0, 5.0, 0.5)
```

<a id="Z9.2"></a>

## Z9.2 — Allocation-Free Counted Range Loops & Inline Range Deforestation

Exhibit [Z9.2](../../../../../docs/design/05-reference/bip045_the-optimization-zoo.md#Z9.2) of BIP045.

```babble
def countEven = fn (n: int): int -> (
    var count = 0
    for i in 0..<n do (
        if (0..100).step(2).contains(i) then (count += 1)
    )
    count
)
```

```hir
;; hir -O2 fn=countEven
fn countEven (n:int) -> int {nothrow unique}
  (def count 0:int)
  (block
    (def $min#0 (if (<:bool var(n) 101:int) var(n) 101:int))
    (for-range i ..< 0:int var($min#0)
      (block
        (if (==:bool (%:int var(i) 2:int) 0:int) (box (set count += 1:int))))))
  var(count)
```

<a id="Z9.2-After"></a>

## Z9.2 — After

The After program of exhibit [Z9.2](../../../../../docs/design/05-reference/bip045_the-optimization-zoo.md#Z9.2), which shows the work left at run time rather than an equivalent program, runs in every mode.

```babble
def countEven = fn (n: int): int -> (
    var count = 0
    var i = 0
    while i < n do (
        if 0 <= i and i <= 100 and (i - 0) % 2 == 0 then (count += 1)
        i += 1
    )
    count
)
```

<a id="Z9.3"></a>

## Z9.3 — Power-of-Two & Non-Negative Floored `%` / `//` Strength Reduction

Exhibit [Z9.3](../../../../../docs/design/05-reference/bip045_the-optimization-zoo.md#Z9.3) of BIP045.

```babble
def bucket = fn (n: int): int -> (
    var acc = 0
    for i in 0..<n do (
        acc += (i % 8) + (i // 8) + (i % 10)
    )
    acc
)
```

```babble
# babble equivalent fn=bucket
def bucket = fn (n: int): int -> (
    var acc = 0
    for i in 0..<n do (
        # i mod 8 -> single bitmask; i // 8 -> single right shift;
        # i mod 10 -> direct unsigned-safe remainder (since i >= 0) — zero Math.floor* calls
        acc += (i % 8) + (i // 8) + (i % 10)
    )
    acc
)
```

<a id="Z9.4"></a>

## Z9.4 — Constant-Space Self Tail-Call Elimination (TCE)

Exhibit [Z9.4](../../../../../docs/design/05-reference/bip045_the-optimization-zoo.md#Z9.4) of BIP045.

```babble
def sumTo = fn (n: int, acc: int): int -> (
    if n <= 0 then (acc) else (sumTo(n - 1, acc + n))
)
```

```hir
;; hir -O2 fn=sumTo
fn sumTo (n:int, acc:int) -> int {nothrow unique}
  (if (<=:bool var(n) 0:int) var(acc) (tail-call sumTo (-:int var(n) 1:int) (+:int var(acc) var(n))))
```

<a id="Z9.4-After"></a>

## Z9.4 — After

The After program of exhibit [Z9.4](../../../../../docs/design/05-reference/bip045_the-optimization-zoo.md#Z9.4), which shows the work left at run time rather than an equivalent program, runs in every mode.

```babble
def sumTo = fn (n: int, acc: int): int -> (
    var curN = n
    var curAcc = acc
    while curN > 0 do (
        def nextN = curN - 1
        def nextAcc = curAcc + curN
        curN = nextN
        curAcc = nextAcc
    )
    curAcc
)
```

<a id="Z9.5"></a>

## Z9.5 — Immutable `def` Value Capture, `ACC_FINAL` Fields & TDZ-Free Reads

Exhibit [Z9.5](../../../../../docs/design/05-reference/bip045_the-optimization-zoo.md#Z9.5) of BIP045.

```babble
def PI = 3.141592653589793

def makeScaler = fn (scale: double): fn (double): double -> (
    # `scale` is immutable `def` -> captured by value (no DoubleCell allocation)
    # `PI` is definitely-initialized top-level `def` -> constant-folded, no TDZ check
    fn (x: double): double -> (x * scale * PI)
)
```

```babble
# babble equivalent fn=makeScaler
def PI = 3.141592653589793

def makeScaler = fn (scale: double): fn (double): double -> (
    # Closure stores raw `scale: double` directly and reads cached constant `PI`
    fn (x: double): double -> (x * scale * 3.141592653589793)
)
```

<a id="Z9.6"></a>

## Z9.6 — Static Dispatch, `fastRecord`, Jump Tables, Devirtualization & Inline Caches

Exhibit [Z9.6](../../../../../docs/design/05-reference/bip045_the-optimization-zoo.md#Z9.6) of BIP045.

```babble
# skip interpreter-lean: unsupported: 'match'
def Shape = interface (
    def area: fn (): double
)
def Circle = record (r: double) implements Shape (
    def area = fn (): double -> (3.141592653589793 * this.r * this.r)
)

def dayType = fn (d: int): string -> (
    match d
        case 1 or 2 or 3 or 4 or 5 then ("weekday")
        case 6 or 7 then ("weekend")
        else ("invalid")
)

# In a closed-world Wasm program where Circle is the sole Shape:
def measure = fn (s: Shape): double -> (s.area())
```

```wat
;; wat -O2 fn=measure
(func $M0_fn5_measure (type $t1) (param $s (ref null $Any)) (result f64)
    (local $v_$recurse (ref null $Any))
    (local $$devRecv (ref null $C0_Circle))
    local.get 0
    ref.cast (ref $C0_Circle)
    local.set 2
    local.get 2
    ref.as_non_null
    call $M0_fn3_area
  )
```

<a id="Z9.6-After"></a>

## Z9.6 — After

The After program of exhibit [Z9.6](../../../../../docs/design/05-reference/bip045_the-optimization-zoo.md#Z9.6), which shows the work left at run time rather than an equivalent program, runs in every mode.

```babble
# skip interpreter-lean: unsupported: 'match'
def Shape = interface (
    def area: fn (): double
)

def Circle = record (r: double) implements Shape (
    def area = fn (): double -> (3.141592653589793 * this.r * this.r)
)

def dayType = fn (d: int): string -> (
    match d
        case 1 or 2 or 3 or 4 or 5 then ("weekday")
        case 6 or 7 then ("weekend")
        else ("invalid")
)

# In a closed-world Wasm program where Circle is the sole Shape:

# `dayType` dispatches in O(1) via an indexed jump table (not 7 sequential comparisons).
# `measure` in Wasm calls Circle's `area` directly without any interface-table lookup:
def measure = fn (s: Circle): double -> (s.area())
```

<a id="Z9.7"></a>

## Z9.7 — Live-Range Slot Coloring, Dead-Result Suppression & AOT Tree-Shaking

Exhibit [Z9.7](../../../../../docs/design/05-reference/bip045_the-optimization-zoo.md#Z9.7) of BIP045.

```babble
def staged = fn (x: int): int -> (
    def a = x + 1
    def b = a * 2  # `a` is dead after this line
    def c = b + 3  # `b` is dead after this line
    c
)
```

<a id="Z9.7-After"></a>

## Z9.7 — After

The After program of exhibit [Z9.7](../../../../../docs/design/05-reference/bip045_the-optimization-zoo.md#Z9.7), which shows the work left at run time rather than an equivalent program, runs in every mode.

```babble
def staged = fn (x: int): int -> (
    # `a`, `b`, and `c` have disjoint lifetimes and share a single local slot:
    var slot = x + 1
    slot = slot * 2
    slot = slot + 3
    slot
)
```

<a id="Z9.8"></a>

## Z9.8 — Bounds-Driven Array BCE, Inline `div_u`/`rem_u` & `validateStep` Elision

Exhibit [Z9.8](../../../../../docs/design/05-reference/bip045_the-optimization-zoo.md#Z9.8) of BIP045.

```babble
def sumScaled = fn (a: array of int, d: int): int -> (
    if d <= 0 then (return 0)
    var s = 0
    for i in 0..<a.size() do (
        s += a.get(i) + (i // d)
    )
    s
)
```

```wat
;; wat -O2 fn=sumScaled
(func $M0_fn1_sumScaled (type $t1) (param $a (ref null $Any)) (param $d i32) (result i32)
    (local $v_s i32)
    (local $v_$recurse (ref null $Any))
    (local $$stTmp i32)
    (local $$rStart i32)
    (local $$rEnd i32)
    (local $$forRes (ref null $Any))
    (local $$rLast i32)
    (local $$rIdx i32)
    (local $v_i i32)
    (local $$stTmp i32)
    (local $$stTmp i32)
    local.get 1
    i32.const 0
    i32.le_s
    if
      i32.const 0
      return
      drop
    end
    i32.const 0
    local.tee 2
    drop
    i32.const 0
    local.set 5
    local.get 0
    ref.cast (ref $IntArray)
    struct.get $IntArray 1
    array.len
    local.set 6
    ref.null $Any
    local.set 7
    block (result (ref null $Any))
      local.get 5
      local.get 6
      i32.lt_s
      if
        local.get 6
        i32.const 1
        i32.sub
        local.set 8
        local.get 5
        local.set 9
        loop
          block
            local.get 9
            local.tee 10
            drop
            local.get 2
            local.get 0
            ref.cast (ref $IntArray)
            struct.get $IntArray 1
            local.get 10
            array.get $I32Arr
            local.get 10
            local.get 1
            i32.div_u
            i32.add
            i32.add
            local.tee 2
            call $box_int
            local.set 7
          end
          local.get 9
          local.get 8
          i32.ne
          if
            local.get 9
            i32.const 1
            i32.add
            local.set 9
            br 1
          end
        end
      end
      local.get 7
    end
    drop
    local.get 2
  )
```

<a id="Z9.8-After"></a>

## Z9.8 — After

The After program of exhibit [Z9.8](../../../../../docs/design/05-reference/bip045_the-optimization-zoo.md#Z9.8), which shows the work left at run time rather than an equivalent program, runs in every mode.

```babble
def sumScaled = fn (a: array of int, d: int): int -> (
    if d <= 0 then (return 0)
    var s = 0
    # `0 <= i < a.size()` elides Wasm `$arr_check_bounds`; `i >= 0` & `d >= 1` lowers `//` to `IDIV` / `i32.div_u`:
    for i in 0..<a.size() do (
        s += a.get(i) + (i // d)
    )
    s
)
```

<a id="Z9.9"></a>

## Z9.9 — Overlap-Safe Bulk Array Copy/Fill & Little-Endian Multi-Byte Fusion

Exhibit [Z9.9](../../../../../docs/design/05-reference/bip045_the-optimization-zoo.md#Z9.9) of BIP045.

```babble
# skip interpreter-lean: unsupported: type byte
def cloneAndRead32 = fn (src: array of byte): int -> (
    def dst = array of byte (src.size())
    var i = 0
    while i < src.size() do (
        dst.set(i, src.get(i))
        i += 1
    )
    (int(dst.get(0)) & 255) | ((int(dst.get(1)) & 255) << 8) | ((int(dst.get(2)) & 255) << 16) | ((int(dst.get(3)) & 255) << 24)
)
```

```hir
;; hir -O2 fn=cloneAndRead32
fn cloneAndRead32 (src:obj) -> int {pure unique}
  (block
    (def $cse0 (array-op SIZE var(src)))
    (def dst (array-new SIZE var($cse0)))
    (array-op COPY var(dst) 0:int var(src) 0:int var($cse0)))
  (array-op GET_I32_LE var(dst) 0:int)
```

<a id="Z9.9-After"></a>

## Z9.9 — After

The After program of exhibit [Z9.9](../../../../../docs/design/05-reference/bip045_the-optimization-zoo.md#Z9.9), which shows the work left at run time rather than an equivalent program, runs in every mode.

```babble
# skip interpreter-lean: unsupported: type byte
def cloneAndRead32 = fn (src: array of byte): int -> (
    def dst = array of byte (src.size())
    # Loop fuses to `System.arraycopy` / `array.copy`; 4-byte OR tree fuses to `VarHandle` `INT_LE`:
    for i in 0..<src.size() do (
        dst.set(i, src.get(i))
    )
    (int(dst.get(0)) & 255) | ((int(dst.get(1)) & 255) << 8) | ((int(dst.get(2)) & 255) << 16) | ((int(dst.get(3)) & 255) << 24)
)
```

[← Enclosure 8 — E-Graph Pipeline & Algebraic Loop Rewrites (`-O2`)](pipeline_rewrites.batest.md) · [BIP045](../../../../../docs/design/05-reference/bip045_the-optimization-zoo.md) · [Feeding Time — How the Animals Cooperate →](showcases.batest.md)
