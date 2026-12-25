# Flagset HIR, Optimizer, and WebAssembly 3.0 Lowering (`BIP082-P2`)

Verifies unboxed `int`/`long` (`I`/`J` on JVM, `i32`/`i64` on WasmGC) representation, constant folding, `bitCount`/`popcnt` for `size()`, `trailingZeros`/`ctz` + `m &= m - 1` bit-scan loops, and `BIP047` `size()` bounds.

```skip
interpreter-lean: unsupported: flagset
```

```babble
# babble preamble
def Perm = enum (
    def READ
    def WRITE
    def EXEC
)
def WideFlag = enum of long (
    def LOW = 1L
    def MID = 1L << 32
    def TOP = 1L << 63
)
```

## Unboxed 32-bit flagset algebra and membership lower to raw int ops

```babble
def combine = fn (a: flagset of Perm, b: flagset of Perm): bool -> (
    def merged = (a | b) & ~flagset(Perm.EXEC)
    Perm.READ in merged
)
assert(combine(flagset(Perm.READ), flagset(Perm.EXEC)))
assert(not combine(flagset(Perm.WRITE), flagset(Perm.EXEC)))
```

```hir
;; hir -O0 fn=combine
fn combine (a:int, b:int) -> bool {nothrow unique}
  (def merged (&:int (|:int var(a) var(b)) (^:int (flagset-op.enum_bit Perm (enum-const Perm.EXEC#2)) 7:int)))
  (!=:bool (&:int (flagset-op.enum_bit Perm (enum-const Perm.READ#0)) var(merged)) 0:int)
```

```hir
;; hir -O1 fn=combine
fn combine (a:int, b:int) -> bool {nothrow unique}
  (def merged (&:int (|:int var(a) var(b)) 3:int))
  (!=:bool (&:int 1:int var(merged)) 0:int)
```

```hir
;; hir -O2 fn=combine
fn combine (a:int, b:int) -> bool {nothrow unique}
  (def merged (&:int (|:int var(a) var(b)) 3:int))
  (!=:bool (&:int 1:int var(merged)) 0:int)
```

```wat
;; wat -O1 fn=combine
(func $M0_fn3_combine (type $t1) (param $a i32) (param $b i32) (result i32)
  (local $v_merged i32)
  local.get 0
  local.get 1
  i32.or
  i32.const 3
  i32.and
  local.set 2
  i32.const 1
  local.get 2
  i32.and
  i32.const 0
  i32.ne
)
```

## Unboxed 64-bit flagset size lowers to popcnt with bounded return

```babble
def countWide = fn (fs: flagset of WideFlag): int(0..3) -> (
    fs.size()
)
assert(countWide(flagset(WideFlag.LOW, WideFlag.TOP)) == 2)
```

```hir
;; hir -O0 fn=countWide
fn countWide (fs:long) -> int {nothrow unique}
  (flagset-op.size WideFlag var(fs))
```

```hir
;; hir -O1 fn=countWide
fn countWide (fs:long) -> int {nothrow unique}
  (flagset-op.size WideFlag var(fs))
```

```hir
;; hir -O2 fn=countWide
fn countWide (fs:long) -> int {nothrow unique}
  (flagset-op.size WideFlag var(fs))
```

```wat
;; wat -O1 fn=countWide
(func $M0_fn3_countWide (type $t1) (param $fs i64) (result i32)
  local.get 0
  i64.popcnt
  i32.wrap_i64
)
```

## Constant flagset expressions fold completely at -O1

```babble
def folded = fn (): int -> (
    def rw = flagset(Perm.READ, Perm.WRITE)
    def inv = ~rw
    def sz = rw.size() + inv.size()
    if Perm.EXEC in inv then (sz) else (0)
)
assert(folded() == 3)
```

```hir
;; hir -O0 fn=folded
fn folded () -> int {nothrow unique}
  (def rw (|:int (flagset-op.enum_bit Perm (enum-const Perm.READ#0)) (flagset-op.enum_bit Perm (enum-const Perm.WRITE#1))))
  (def inv (^:int var(rw) 7:int))
  (def sz (+:int (flagset-op.size Perm var(rw)) (flagset-op.size Perm var(inv))))
  (if (!=:bool (&:int (flagset-op.enum_bit Perm (enum-const Perm.EXEC#2)) var(inv)) 0:int) (block var(sz)) (block 0:int))
```

```hir
;; hir -O1 fn=folded
fn folded () -> int {nothrow unique}
  3:int
```

```hir
;; hir -O2 fn=folded
fn folded () -> int {nothrow unique}
  3:int
```

## Zero-allocation for loop lowers to bit-scan loop with trailing zeros

```babble
def sumOrdinals = fn (fs: flagset of Perm): int -> (
    var acc = 0
    for p in fs do (
        acc += p.ordinal
    )
    acc
)
assert(sumOrdinals(flagset(Perm.WRITE, Perm.EXEC)) == 3)
```

```hir
;; hir -O0 fn=sumOrdinals
fn sumOrdinals (fs:int) -> int {nothrow unique}
  (def acc 0:int)
  (for p in var(fs)
    (block
      (set acc += (enum-op.ordinal var(p)))))
  var(acc)
```

```hir
;; hir -O1 fn=sumOrdinals
fn sumOrdinals (fs:int) -> int {nothrow unique}
  (def acc 0:int)
  (for p in var(fs)
    (block
      (set acc += (enum-op.ordinal var(p)))))
  var(acc)
```

```hir
;; hir -O2 fn=sumOrdinals
fn sumOrdinals (fs:int) -> int {nothrow unique}
  (def acc 0:int)
  (for p in var(fs)
    (block
      (set acc += (enum-op.ordinal var(p)))))
  var(acc)
```

```wat
;; wat -O1 fn=sumOrdinals
(func $M0_fn3_sumOrdinals (type $t1) (param $fs i32) (result i32)
  (local $v_acc i32)
  (local $$fsMask i32)
  (local $$fsTbl (ref $AnyArr))
  (local $$fsTz i32)
  (local $v_p (ref null $Any))
  i32.const 0
  local.set 1
  local.get 0
  local.set 2
  call $fs_bittable_E0_Perm
  local.set 3
  block
    loop
      local.get 2
      i32.eqz
      if
        br 2
      end
      local.get 2
      i32.ctz
      local.set 4
      local.get 2
      local.get 2
      i32.const 1
      i32.sub
      i32.and
      local.set 2
      local.get 3
      local.get 4
      array.get $AnyArr
      local.set 5
      local.get 1
      local.get 5
      ref.cast (ref $C0_Perm)
      struct.get $C0_Perm 2
      i32.add
      local.set 1
      br 0
    end
  end
  local.get 1
)
```
