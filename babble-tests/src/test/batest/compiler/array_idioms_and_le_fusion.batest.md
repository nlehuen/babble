# `-O2` Bulk Array Copy/Fill & Little-Endian Multi-Byte Fusion (`BIP064-I4`)

References: `BIP064-I4`, `HirArrayIdiomPass`, `ByteArrayLittleEndian`, `ArraySupport`, `WasmBulkArrayOpsGen`.

```babble
# babble preamble
def u8 = fn (v: int): byte -> (byte((v << 24) >> 24))
def r32 = fn (b: array of byte, o: int): int -> (
    (int(b.get(o)) & 255) | ((int(b.get(o + 1)) & 255) << 8) | ((int(b.get(o + 2)) & 255) << 16) | (int(b.get(o + 3)) << 24)
)
```

```skip
interpreter-lean: unsupported: type byte
```

## Counted while and for loops fuse to COPY and FILL across JVM and Wasm 3.0

```babble
def copyAndFill = fn (s: array of byte, p: byte): array of byte -> (
    def o = array of byte (s.size() + 3)
    var i = 0
    while i < s.size() do (o.set(i + 1, s.get(i)); i = i + 1)
    for k in 0..<2 do (o.set(k, p))
    o
)
def r = copyAndFill((array of byte).of(byte(10), byte(20)), byte(9))
assert(r.get(0) == 9 and r.get(1) == 9 and r.get(2) == 20 and r.get(4) == 0)
```

```hir
;; hir -O0 fn=copyAndFill
fn copyAndFill (s:obj, p:byte) -> obj {pure unique}
  (def o (array-new SIZE (+:int (array-op SIZE var(s)) 3:int)))
  (def i 0:int)
  (while (<:bool var(i) (array-op SIZE var(s)))
    (block
      (array-op SET var(o) (+:int var(i) 1:int) (array-op GET var(s) var(i)))
      (set i (+:int var(i) 1:int))))
  (for-range k ..< 0:int 2:int
    (block
      (array-op SET var(o) var(k) var(p))))
  var(o)
```

```hir
;; hir -O1 fn=copyAndFill
fn copyAndFill (s:obj, p:byte) -> obj {pure unique}
  (def o (array-new SIZE (+:int (array-op SIZE var(s)) 3:int)))
  (def i 0:int)
  (while (<:bool var(i) (array-op SIZE var(s)))
    (block
      (array-op SET var(o) (+:int var(i) 1:int) (array-op GET var(s) var(i)))
      (set i (+:int var(i) 1:int))))
  (for-range k ..< 0:int 2:int
    (block
      (array-op SET var(o) var(k) var(p))))
  var(o)
```

```hir
;; hir -O2 fn=copyAndFill
fn copyAndFill (s:obj, p:byte) -> obj {pure unique}
  (block
    (def $cse0 (array-op SIZE var(s)))
    (def o (array-new SIZE (+:int var($cse0) 3:int)))
    (array-op COPY var(o) 1:int var(s) 0:int var($cse0)))
  (array-op FILL var(o) 0:int 2:int var(p))
  var(o)
```

```wat
;; wat -O2 fn=copyAndFill
(func $M0_fn3_copyAndFill (type $t1) (param $s (ref null $Any)) (param $p i32) (result (ref null $Any))
    (local $v_o (ref null $Any))
    (local $v_$recurse (ref null $Any))
    (local $v_$cse0 i32)
    (local $$stTmp i32)
    (local $$stTmp (ref null $Any))
    local.get 0
    ref.cast (ref $ByteArray)
    struct.get $ByteArray 1
    array.len
    local.tee 4
    drop
    global.get $TD_byte
    ref.as_non_null
    local.get 4
    i32.const 3
    i32.add
    i32.const 6
    call $arr_check_neg
    array.new_default $I8Arr
    i32.const 0
    struct.new $ByteArray
    local.tee 2
    drop
    local.get 2
    ref.cast (ref $ByteArray)
    i32.const 1
    local.get 0
    ref.cast (ref $ByteArray)
    i32.const 0
    local.get 4
    i32.const 8
    call $arr_copy_fwd_byte
    ref.null $Any
    drop
    local.get 2
    ref.cast (ref $ByteArray)
    i32.const 0
    i32.const 2
    local.get 1
    i32.const 9
    call $arr_fill_byte
    ref.null $Any
    drop
    local.get 2
  )
```

## Reused counter across class array fields fuses both loops to FILL

```babble
def Tables = class () (
    def s: mut array of short = array of short (3)
    def l: mut array of long = array of long (3)
    def reset = fn mut () -> (
        var i = 0
        while i < 3 do (this.s.set(i, short(5)); i += 1)
        i = 0
        while i < 3 do (this.l.set(i, 99L); i += 1)
        ()
    )
)
def t = Tables()
t.reset()
assert(t.s.get(2) == 5 and t.l.get(2) == 99L)
```

```hir
;; hir -O0 fn=Tables.reset
fn Tables.reset () -> obj {mut unique}
  (def i 0:int)
  (while (<:bool var(i) 3:int)
    (block
      (array-op SET (get-this-field s) var(i) (convert.checked[short] 5:int))
      (set i += 1:int)))
  (set i 0:int)
  (while (<:bool var(i) 3:int)
    (block
      (array-op SET (get-this-field l) var(i) 99:long)
      (set i += 1:int)))
  (block)
```

```hir
;; hir -O1 fn=Tables.reset
fn Tables.reset () -> obj {mut unique}
  (def i 0:int)
  (block
    (def $licm0 (get-this-field s))
    (while (<:bool var(i) 3:int)
      (block
        (array-op SET var($licm0) var(i) 5:short)
        (set i += 1:int))))
  (set i 0:int)
  (block
    (def $licm1 (get-this-field l))
    (while (<:bool var(i) 3:int)
      (block
        (array-op SET var($licm1) var(i) 99:long)
        (set i += 1:int))))
  (block)
```

```hir
;; hir -O2 fn=Tables.reset
fn Tables.reset () -> obj {mut unique}
  (array-op FILL (get-this-field s) 0:int 3:int 5:short)
  (array-op FILL (get-this-field l) 0:int 3:int 99:long)
  (block)
```

## Little-endian 16-bit and 32-bit reads and writes (including + / ^ and unmasked top byte)

```babble
def rw = fn (b: mut array of byte, x: int): int -> (
    b.set(0, u8(x)); b.set(1, u8(x >>> 8))
    ((int(b.get(0)) & 255) + ((int(b.get(1)) & 255) << 8)) + ((int(b.get(2)) & 255) ^ ((int(b.get(3)) & 255) << 8) ^ ((int(b.get(4)) & 255) << 16) ^ (int(b.get(5)) << 24))
)
assert(rw(array of byte (6), 4660) == 4660)
```

```hir
;; hir -O0 fn=rw
fn rw (b:obj, x:int) -> int {unique}
  (array-op SET var(b) 0:int (call-fn u8 var(x)))
  (array-op SET var(b) 1:int (call-fn u8 (>>>:int var(x) 8:int)))
  (+:int (+:int (&:int (proven-convert[int] (array-op GET var(b) 0:int)) 255:int) (<<:int (&:int (proven-convert[int] (array-op GET var(b) 1:int)) 255:int) 8:int)) (^:int (^:int (^:int (&:int (proven-convert[int] (array-op GET var(b) 2:int)) 255:int) (<<:int (&:int (proven-convert[int] (array-op GET var(b) 3:int)) 255:int) 8:int)) (<<:int (&:int (proven-convert[int] (array-op GET var(b) 4:int)) 255:int) 16:int)) (<<:int (proven-convert[int] (array-op GET var(b) 5:int)) 24:int)))
```

```hir
;; hir -O1 fn=rw
fn rw (b:obj, x:int) -> int {unique}
  (array-op SET var(b) 0:int (proven-convert[byte] var(x)))
  (array-op SET var(b) 1:int (block
      (def v (>>>:int var(x) 8:int))
      (proven-convert[byte] var(v))))
  (+:int (+:int (&:int (proven-convert[int] (array-op GET var(b) 0:int)) 255:int) (<<:int (&:int (proven-convert[int] (array-op GET var(b) 1:int)) 255:int) 8:int)) (^:int (^:int (^:int (&:int (proven-convert[int] (array-op GET var(b) 2:int)) 255:int) (<<:int (&:int (proven-convert[int] (array-op GET var(b) 3:int)) 255:int) 8:int)) (<<:int (&:int (proven-convert[int] (array-op GET var(b) 4:int)) 255:int) 16:int)) (<<:int (proven-convert[int] (array-op GET var(b) 5:int)) 24:int)))
```

```hir
;; hir -O2 fn=rw
fn rw (b:obj, x:int) -> int {unique}
  (array-op SET_I16_LE var(b) 0:int var(x))
  (+:int (array-op GET_U16_LE var(b) 0:int) (array-op GET_I32_LE var(b) 2:int))
```

## Little-endian 32-bit shift-write and 64-bit read from two inlined 32-bit halves

```babble
def rw64 = fn (b: mut array of byte, v: int): long -> (
    b.set(0, u8(v)); b.set(1, u8(v >>> 8)); b.set(2, u8(v >>> 16)); b.set(3, u8(v >>> 24))
    (long(r32(b, 0)) & 4294967295L) | (long(r32(b, 4)) << 32)
)
```

```hir
;; hir -O0 fn=rw64
fn rw64 (b:obj, v:int) -> long {unique}
  (array-op SET var(b) 0:int (call-fn u8 var(v)))
  (array-op SET var(b) 1:int (call-fn u8 (>>>:int var(v) 8:int)))
  (array-op SET var(b) 2:int (call-fn u8 (>>>:int var(v) 16:int)))
  (array-op SET var(b) 3:int (call-fn u8 (>>>:int var(v) 24:int)))
  (|:long (&:long (proven-convert[long] (call-fn r32 var(b) 0:int)) 4294967295:long) (<<:long (proven-convert[long] (call-fn r32 var(b) 4:int)) 32:int))
```

```hir
;; hir -O1 fn=rw64
fn rw64 (b:obj, v:int) -> long {unique}
  (array-op SET var(b) 0:int (proven-convert[byte] var(v#1)))
  (array-op SET var(b) 1:int (block
      (def v#2 (>>>:int var(v#1) 8:int))
      (proven-convert[byte] var(v#2))))
  (array-op SET var(b) 2:int (block
      (def v#3 (>>>:int var(v#1) 16:int))
      (proven-convert[byte] var(v#3))))
  (array-op SET var(b) 3:int (block
      (def v#4 (>>>:int var(v#1) 24:int))
      (proven-convert[byte] var(v#4))))
  (|:long (&:long (proven-convert[long] (call-fn r32 var(b) 0:int)) 4294967295:long) (<<:long (proven-convert[long] (call-fn r32 var(b) 4:int)) 32:int))
```

```hir
;; hir -O2 fn=rw64
fn rw64 (b:obj, v:int) -> long {unique}
  (array-op SET_I32_LE var(b) 0:int var(v))
  (array-op GET_I64_LE var(b) 0:int)
```

## Direct 8-lane 64-bit little-endian store

```babble
def write64 = fn (b: mut array of byte, o: int, v: long) -> (
    b.set(o, u8(int(v & 255L))); b.set(o + 1, u8(int((v >>> 8) & 255L)))
    b.set(o + 2, u8(int((v >>> 16) & 255L))); b.set(o + 3, u8(int((v >>> 24) & 255L)))
    b.set(o + 4, u8(int((v >>> 32) & 255L))); b.set(o + 5, u8(int((v >>> 40) & 255L)))
    b.set(o + 6, u8(int((v >>> 48) & 255L))); b.set(o + 7, u8(int((v >>> 56) & 255L)))
)
```

```hir
;; hir -O0 fn=write64
fn write64 (b:obj, o:int, v:long) -> obj {unique}
  (array-op SET var(b) var(o) (call-fn u8 (convert.checked[int] (&:long var(v) 255:long))))
  (array-op SET var(b) (+:int var(o) 1:int) (call-fn u8 (convert.checked[int] (&:long (>>>:long var(v) 8:int) 255:long))))
  (array-op SET var(b) (+:int var(o) 2:int) (call-fn u8 (convert.checked[int] (&:long (>>>:long var(v) 16:int) 255:long))))
  (array-op SET var(b) (+:int var(o) 3:int) (call-fn u8 (convert.checked[int] (&:long (>>>:long var(v) 24:int) 255:long))))
  (array-op SET var(b) (+:int var(o) 4:int) (call-fn u8 (convert.checked[int] (&:long (>>>:long var(v) 32:int) 255:long))))
  (array-op SET var(b) (+:int var(o) 5:int) (call-fn u8 (convert.checked[int] (&:long (>>>:long var(v) 40:int) 255:long))))
  (array-op SET var(b) (+:int var(o) 6:int) (call-fn u8 (convert.checked[int] (&:long (>>>:long var(v) 48:int) 255:long))))
  (array-op SET var(b) (+:int var(o) 7:int) (call-fn u8 (convert.checked[int] (&:long (>>>:long var(v) 56:int) 255:long))))
```

```hir
;; hir -O1 fn=write64
fn write64 (b:obj, o:int, v:long) -> obj {unique}
  (array-op SET var(b) var(o) (block
      (def v#2 (proven-convert[int] (&:long var(v#1) 255:long)))
      (proven-convert[byte] var(v#2))))
  (array-op SET var(b) (+:int var(o) 1:int) (block
      (def v#3 (proven-convert[int] (&:long (>>>:long var(v#1) 8:int) 255:long)))
      (proven-convert[byte] var(v#3))))
  (array-op SET var(b) (+:int var(o) 2:int) (block
      (def v#4 (proven-convert[int] (&:long (>>>:long var(v#1) 16:int) 255:long)))
      (proven-convert[byte] var(v#4))))
  (array-op SET var(b) (+:int var(o) 3:int) (block
      (def v#5 (proven-convert[int] (&:long (>>>:long var(v#1) 24:int) 255:long)))
      (proven-convert[byte] var(v#5))))
  (array-op SET var(b) (+:int var(o) 4:int) (block
      (def v#6 (proven-convert[int] (&:long (>>>:long var(v#1) 32:int) 255:long)))
      (proven-convert[byte] var(v#6))))
  (array-op SET var(b) (+:int var(o) 5:int) (block
      (def v#7 (proven-convert[int] (&:long (>>>:long var(v#1) 40:int) 255:long)))
      (proven-convert[byte] var(v#7))))
  (array-op SET var(b) (+:int var(o) 6:int) (block
      (def v#8 (proven-convert[int] (&:long (>>>:long var(v#1) 48:int) 255:long)))
      (proven-convert[byte] var(v#8))))
  (array-op SET var(b) (+:int var(o) 7:int) (block
      (def v#9 (proven-convert[int] (&:long (>>>:long var(v#1) 56:int) 255:long)))
      (proven-convert[byte] var(v#9))))
```

```hir
;; hir -O2 fn=write64
fn write64 (b:obj, o:int, v:long) -> obj {unique}
  (array-op SET_I64_LE var(b) var(o) var(v))
```

## Direct 8-lane 64-bit little-endian read

```babble
def r64 = fn (b: array of byte, o: int): long -> (
    (long(b.get(o)) & 255L) | ((long(b.get(o + 1)) & 255L) << 8) |
        ((long(b.get(o + 2)) & 255L) << 16) | ((long(b.get(o + 3)) & 255L) << 24) |
        ((long(b.get(o + 4)) & 255L) << 32) | ((long(b.get(o + 5)) & 255L) << 40) |
        ((long(b.get(o + 6)) & 255L) << 48) | (long(b.get(o + 7)) << 56)
)
```

```hir
;; hir -O0 fn=r64
fn r64 (b:obj, o:int) -> long {pure unique}
  (|:long (|:long (|:long (|:long (|:long (|:long (|:long (&:long (proven-convert[long] (array-op GET var(b) var(o))) 255:long) (<<:long (&:long (proven-convert[long] (array-op GET var(b) (+:int var(o) 1:int))) 255:long) 8:int)) (<<:long (&:long (proven-convert[long] (array-op GET var(b) (+:int var(o) 2:int))) 255:long) 16:int)) (<<:long (&:long (proven-convert[long] (array-op GET var(b) (+:int var(o) 3:int))) 255:long) 24:int)) (<<:long (&:long (proven-convert[long] (array-op GET var(b) (+:int var(o) 4:int))) 255:long) 32:int)) (<<:long (&:long (proven-convert[long] (array-op GET var(b) (+:int var(o) 5:int))) 255:long) 40:int)) (<<:long (&:long (proven-convert[long] (array-op GET var(b) (+:int var(o) 6:int))) 255:long) 48:int)) (<<:long (proven-convert[long] (array-op GET var(b) (+:int var(o) 7:int))) 56:int))
```

```hir
;; hir -O1 fn=r64
fn r64 (b:obj, o:int) -> long {pure unique}
  (|:long (|:long (|:long (|:long (|:long (|:long (|:long (&:long (proven-convert[long] (array-op GET var(b) var(o))) 255:long) (<<:long (&:long (proven-convert[long] (array-op GET var(b) (+:int var(o) 1:int))) 255:long) 8:int)) (<<:long (&:long (proven-convert[long] (array-op GET var(b) (+:int var(o) 2:int))) 255:long) 16:int)) (<<:long (&:long (proven-convert[long] (array-op GET var(b) (+:int var(o) 3:int))) 255:long) 24:int)) (<<:long (&:long (proven-convert[long] (array-op GET var(b) (+:int var(o) 4:int))) 255:long) 32:int)) (<<:long (&:long (proven-convert[long] (array-op GET var(b) (+:int var(o) 5:int))) 255:long) 40:int)) (<<:long (&:long (proven-convert[long] (array-op GET var(b) (+:int var(o) 6:int))) 255:long) 48:int)) (<<:long (proven-convert[long] (array-op GET var(b) (+:int var(o) 7:int))) 56:int))
```

```hir
;; hir -O2 fn=r64
fn r64 (b:obj, o:int) -> long {pure unique}
  (array-op GET_I64_LE var(b) var(o))
```
