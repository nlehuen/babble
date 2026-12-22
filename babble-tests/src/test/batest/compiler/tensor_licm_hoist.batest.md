# Contiguous Tensor LICM Hoisting (`BIP076-P4`, `BIP076-D5`)

Verifies counted-loop hoisting of `OP_HOIST_CONTIG_FLOAT` and `META_DIM`, rewriting of 1-D and
2-D `float` `OP_GET` to `OP_GET_HOISTED_FLOAT`, outer-loop floating across nested counted loops,
and non-contiguous view and mmap/quantized fallbacks.

```skip
babblebabble: tensor runtime not yet implemented in self-hosted interpreter
interpreter-lean: unsupported: tensor
verifier-lean: unsupported: tensor
```

```babble
# babble preamble
def sumView2D = fn (m: tensor of (float, dyn, dyn)): float -> (
    var acc = 0.0f
    for r in 0..<m.dim(0) do (
        for c in 0..<m.dim(1) do (acc = acc + m.get(r, c))
    )
    acc
)
```

## 1D contiguous tensor.get hoisting in counted loop

```babble
def sum1D = fn (t: tensor of (float, dyn)): float -> (
    var acc = 0.0f
    for i in 0..<t.dim(0) do (
        acc = acc + t.get(i)
    )
    acc
)
def t = (tensor of (float, 4)).of(1.5f, 2.5f, 3.0f, 4.0f)
assert(sum1D(t) == 11.0f)
```

```hir
;; hir -O0 fn=sum1D
fn sum1D (t:obj) -> float {pure unique}
  (def acc 0.0:float)
  (for-range i ..< 0:int (tensor-op META_DIM var(t) 0:int)
    (block
      (set acc (+:float var(acc) (tensor-op OP_GET var(t) var(i))))))
  var(acc)
```

```hir
;; hir -O1 fn=sum1D
fn sum1D (t:obj) -> float {pure unique}
  (def acc 0.0:float)
  (block
    (def $licm0 (tensor-op OP_HOIST_CONTIG_FLOAT var(t)))
    (def $licm1 (tensor-op META_DIM var(t) 0:int))
    (for-range i ..< 0:int (tensor-op META_DIM var(t) 0:int)
      (block
        (set acc (+:float var(acc) (tensor-op OP_GET_HOISTED_FLOAT var($licm0) var(t) var(i) var($licm1)))))))
  var(acc)
```

```hir
;; hir -O2 fn=sum1D
fn sum1D (t:obj) -> float {pure unique}
  (def acc 0.0:float)
  (block
    (def $licm0 (tensor-op OP_HOIST_CONTIG_FLOAT var(t)))
    (def $licm1 (tensor-op META_DIM var(t) 0:int))
    (for-range i ..< 0:int (tensor-op META_DIM var(t) 0:int)
      (block
        (set acc (+:float var(acc) (tensor-op OP_GET_HOISTED_FLOAT var($licm0) var(t) var(i) var($licm1)))))))
  var(acc)
```

```wat
;; wat -O2 fn=sum1D
(func $M0_fn2_sum1D (type $t1) (param $t (ref null $Any)) (result f32)
  (local $v_acc f32)
  (local $v_$licm20 (ref null $Any))
  (local $v_$licm21 i32)
  (local $$hcT (ref $Tensor))
  (local $$tDim0 (ref $Tensor))
  (local $$tDimSh0 (ref $I32Arr))
  (local $$tDimAx0 i32)
  (local $$rStart i32)
  (local $$rEnd i32)
  (local $$tDim1 (ref $Tensor))
  (local $$tDimSh1 (ref $I32Arr))
  (local $$tDimAx1 i32)
  (local $$rLast i32)
  (local $$rIdx i32)
  (local $v_i i32)
  (local $$hgArr (ref null $Any))
  (local $$hgIdx i32)
  f32.const 0.0
  local.set 1
  local.get 0
  ref.cast (ref $Tensor)
  local.set 4
  local.get 4
  struct.get $Tensor 0
  i32.const 0
  i32.eq
  local.get 4
  struct.get $Tensor 3
  i64.const 0
  i64.eq
  i32.and
  local.get 4
  struct.get $Tensor 1
  array.len
  i32.const 1
  i32.eq
  i32.and
  local.get 4
  call $tensor_is_contig
  i32.and
  if (result (ref null $Any))
    global.get $TD_float
    ref.as_non_null
    i32.const 0
    local.get 4
    struct.get $Tensor 5
    ref.cast (ref $F32Arr)
    struct.new $FloatArray
  else
    ref.null $Any
  end
  local.set 2
  local.get 0
  ref.cast (ref $Tensor)
  local.tee 5
  struct.get $Tensor 1
  local.set 6
  i32.const 0
  local.set 7
  local.get 7
  i32.const 0
  i32.lt_s
  if
    local.get 7
    local.get 6
    array.len
    i32.add
    local.set 7
  end
  local.get 6
  local.get 7
  array.get $I32Arr
  local.set 3
  i32.const 0
  local.set 8
  local.get 0
  ref.cast (ref $Tensor)
  local.tee 10
  struct.get $Tensor 1
  local.set 11
  i32.const 0
  local.set 12
  local.get 12
  i32.const 0
  i32.lt_s
  if
    local.get 12
    local.get 11
    array.len
    i32.add
    local.set 12
  end
  local.get 11
  local.get 12
  array.get $I32Arr
  local.set 9
  block
    local.get 8
    local.get 9
    i32.lt_s
    if
      local.get 9
      i32.const 1
      i32.sub
      local.set 13
      local.get 8
      local.set 14
      loop
        block
          local.get 14
          local.set 15
          local.get 1
          local.get 2
          local.set 16
          local.get 15
          local.set 17
          local.get 16
          ref.is_null
          if (result f32)
            local.get 0
            ref.cast (ref $Tensor)
            local.get 17
            array.new_fixed $I32Arr 1
            call $tensor_get
            i32.const 11
            call $unbox_float
          else
            local.get 16
            ref.cast (ref $FloatArray)
            struct.get $FloatArray 2
            local.get 17
            array.get $F32Arr
          end
          f32.add
          local.set 1
        end
        local.get 14
        local.get 13
        i32.ne
        if
          local.get 14
          i32.const 1
          i32.add
          local.set 14
          br 1
        end
      end
    end
  end
  local.get 1
)
```

## 2D contiguous tensor.get hoisting across nested counted loops

```babble
def sum2D = fn (m: tensor of (float, dyn, dyn)): float -> (
    var acc = 0.0f
    for r in 0..<m.dim(0) do (
        for c in 0..<m.dim(1) do (
            acc = acc + m.get(r, c)
        )
    )
    acc
)
def m = (tensor of (float, 2, 3)).of(1.0f, 2.0f, 3.0f, 4.0f, 5.0f, 6.0f)
assert(sum2D(m) == 21.0f)
```

```hir
;; hir -O0 fn=sum2D
fn sum2D (m:obj) -> float {pure unique}
  (def acc 0.0:float)
  (for-range r ..< 0:int (tensor-op META_DIM var(m) 0:int)
    (block
      (for-range c ..< 0:int (tensor-op META_DIM var(m) 1:int)
        (block
          (set acc (+:float var(acc) (tensor-op OP_GET var(m) var(r) var(c))))))))
  var(acc)
```

```hir
;; hir -O1 fn=sum2D
fn sum2D (m:obj) -> float {pure unique}
  (def acc 0.0:float)
  (block
    (def $licm0 (tensor-op OP_HOIST_CONTIG_FLOAT var(m)))
    (def $licm1 (tensor-op META_DIM var(m) 0:int))
    (def $licm2 (tensor-op META_DIM var(m) 1:int))
    (def $licm3 (tensor-op META_DIM var(m) 1:int))
    (for-range r ..< 0:int (tensor-op META_DIM var(m) 0:int)
      (block
        (block
          (def $licm4 var($licm0))
          (def $licm5 var($licm1))
          (def $licm6 var($licm2))
          (for-range c ..< 0:int var($licm3)
            (block
              (set acc (+:float var(acc) (tensor-op OP_GET_HOISTED_FLOAT var($licm4) var(m) var(r) var(c) var($licm5) var($licm6))))))))))
  var(acc)
```

```hir
;; hir -O2 fn=sum2D
fn sum2D (m:obj) -> float {pure unique}
  (def acc 0.0:float)
  (block
    (def $licm0 (tensor-op OP_HOIST_CONTIG_FLOAT var(m)))
    (def $licm1 (tensor-op META_DIM var(m) 0:int))
    (def $licm2 (tensor-op META_DIM var(m) 1:int))
    (def $licm3 (tensor-op META_DIM var(m) 1:int))
    (for-range r ..< 0:int (tensor-op META_DIM var(m) 0:int)
      (block
        (for-range c ..< 0:int var($licm3)
          (block
            (set acc (+:float var(acc) (tensor-op OP_GET_HOISTED_FLOAT var($licm0) var(m) var(r) var(c) var($licm1) var($licm2)))))))))
  var(acc)
```

```wat
;; wat -O2 fn=sum2D
(func $M0_fn2_sum2D (type $t1) (param $m (ref null $Any)) (result f32)
  (local $v_acc f32)
  (local $v_$licm25 (ref null $Any))
  (local $v_$licm26 i32)
  (local $v_$licm27 i32)
  (local $v_$licm28 i32)
  (local $$hcT (ref $Tensor))
  (local $$tDim0 (ref $Tensor))
  (local $$tDimSh0 (ref $I32Arr))
  (local $$tDimAx0 i32)
  (local $$tDim1 (ref $Tensor))
  (local $$tDimSh1 (ref $I32Arr))
  (local $$tDimAx1 i32)
  (local $$tDim2 (ref $Tensor))
  (local $$tDimSh2 (ref $I32Arr))
  (local $$tDimAx2 i32)
  (local $$rStart0 i32)
  (local $$rEnd0 i32)
  (local $$tDim3 (ref $Tensor))
  (local $$tDimSh3 (ref $I32Arr))
  (local $$tDimAx3 i32)
  (local $$rLast0 i32)
  (local $$rIdx0 i32)
  (local $v_r i32)
  (local $$rStart1 i32)
  (local $$rEnd1 i32)
  (local $$rLast1 i32)
  (local $$rIdx1 i32)
  (local $v_c i32)
  (local $$hgArr (ref null $Any))
  (local $$hgR i32)
  (local $$hgC i32)
  (local $$hgD1 i32)
  f32.const 0.0
  local.set 1
  local.get 0
  ref.cast (ref $Tensor)
  local.set 6
  local.get 6
  struct.get $Tensor 0
  i32.const 0
  i32.eq
  local.get 6
  struct.get $Tensor 3
  i64.const 0
  i64.eq
  i32.and
  local.get 6
  struct.get $Tensor 1
  array.len
  i32.const 2
  i32.eq
  i32.and
  local.get 6
  call $tensor_is_contig
  i32.and
  if (result (ref null $Any))
    global.get $TD_float
    ref.as_non_null
    i32.const 0
    local.get 6
    struct.get $Tensor 5
    ref.cast (ref $F32Arr)
    struct.new $FloatArray
  else
    ref.null $Any
  end
  local.set 2
  local.get 0
  ref.cast (ref $Tensor)
  local.tee 7
  struct.get $Tensor 1
  local.set 8
  i32.const 0
  local.set 9
  local.get 9
  i32.const 0
  i32.lt_s
  if
    local.get 9
    local.get 8
    array.len
    i32.add
    local.set 9
  end
  local.get 8
  local.get 9
  array.get $I32Arr
  local.set 3
  local.get 0
  ref.cast (ref $Tensor)
  local.tee 10
  struct.get $Tensor 1
  local.set 11
  i32.const 1
  local.set 12
  local.get 12
  i32.const 0
  i32.lt_s
  if
    local.get 12
    local.get 11
    array.len
    i32.add
    local.set 12
  end
  local.get 11
  local.get 12
  array.get $I32Arr
  local.set 4
  local.get 0
  ref.cast (ref $Tensor)
  local.tee 13
  struct.get $Tensor 1
  local.set 14
  i32.const 1
  local.set 15
  local.get 15
  i32.const 0
  i32.lt_s
  if
    local.get 15
    local.get 14
    array.len
    i32.add
    local.set 15
  end
  local.get 14
  local.get 15
  array.get $I32Arr
  local.set 5
  i32.const 0
  local.set 16
  local.get 0
  ref.cast (ref $Tensor)
  local.tee 18
  struct.get $Tensor 1
  local.set 19
  i32.const 0
  local.set 20
  local.get 20
  i32.const 0
  i32.lt_s
  if
    local.get 20
    local.get 19
    array.len
    i32.add
    local.set 20
  end
  local.get 19
  local.get 20
  array.get $I32Arr
  local.set 17
  block
    local.get 16
    local.get 17
    i32.lt_s
    if
      local.get 17
      i32.const 1
      i32.sub
      local.set 21
      local.get 16
      local.set 22
      loop
        block
          local.get 22
          local.set 23
          i32.const 0
          local.set 24
          local.get 5
          local.set 25
          block
            local.get 24
            local.get 25
            i32.lt_s
            if
              local.get 25
              i32.const 1
              i32.sub
              local.set 26
              local.get 24
              local.set 27
              loop
                block
                  local.get 27
                  local.set 28
                  local.get 1
                  local.get 2
                  local.set 29
                  local.get 23
                  local.set 30
                  local.get 28
                  local.set 31
                  local.get 29
                  ref.is_null
                  if (result f32)
                    local.get 0
                    ref.cast (ref $Tensor)
                    local.get 30
                    local.get 31
                    array.new_fixed $I32Arr 2
                    call $tensor_get
                    i32.const 12
                    call $unbox_float
                  else
                    local.get 4
                    local.set 32
                    local.get 29
                    ref.cast (ref $FloatArray)
                    struct.get $FloatArray 2
                    local.get 30
                    local.get 32
                    i32.mul
                    local.get 31
                    i32.add
                    array.get $F32Arr
                  end
                  f32.add
                  local.set 1
                end
                local.get 27
                local.get 26
                i32.ne
                if
                  local.get 27
                  i32.const 1
                  i32.add
                  local.set 27
                  br 1
                end
              end
            end
          end
        end
        local.get 22
        local.get 21
        i32.ne
        if
          local.get 22
          i32.const 1
          i32.add
          local.set 22
          br 1
        end
      end
    end
  end
  local.get 1
)
```

## Non-contiguous transpose and slice view fallback parity

```babble
def checkViews = fn (): float -> (
    def base = (tensor of (float, 2, 3)).of(1.0f, 2.0f, 3.0f, 4.0f, 5.0f, 6.0f)
    sumView2D(base.transpose(0, 1)) + sumView2D(base.slice(0, 1, 2)) + sumView2D(base.slice(1, 1, 3))
)
assert(checkViews() == 52.0f)
```

```hir
;; hir -O0 fn=checkViews
fn checkViews () -> float {pure unique}
  (def base (tensor-op FACTORY_OF 2:int 3:int 1.0:float 2.0:float 3.0:float 4.0:float 5.0:float 6.0:float))
  (+:float (+:float (call-fn sumView2D (tensor-op VIEW_TRANSPOSE var(base) 0:int 1:int)) (call-fn sumView2D (tensor-op VIEW_SLICE var(base) 0:int 1:int 2:int))) (call-fn sumView2D (tensor-op VIEW_SLICE var(base) 1:int 1:int 3:int)))
```

```hir
;; hir -O1 fn=checkViews
fn checkViews () -> float {pure unique}
  (def base (tensor-op FACTORY_OF 2:int 3:int 1.0:float 2.0:float 3.0:float 4.0:float 5.0:float 6.0:float))
  (+:float (block
      (def $try0
        (block
          (def m#1 (tensor-op VIEW_TRANSPOSE var(base) 0:int 1:int))
          (def acc#1 0.0:float)
          (block
            (def $licm0 (tensor-op OP_HOIST_CONTIG_FLOAT var(m#1)))
            (def $licm1 (tensor-op META_DIM var(m#1) 1:int))
            (for-range r#1 ..< 0:int (tensor-op META_DIM var(m#1) 0:int)
              (block
                (block
                  (def $licm2 var($licm0))
                  (for-range c#1 ..< 0:int var($licm1)
                    (block
                      (set acc#1 (+:float var(acc#1) (tensor-op OP_GET_HOISTED_FLOAT var($licm2) var(m#1) var(r#1) var(c#1) 3:int 2:int)))))))))
          var(acc#1)))
      (def $try1
        (block
          (def m#2 (tensor-op VIEW_SLICE var(base) 0:int 1:int 2:int))
          (def acc#2 0.0:float)
          (block
            (def $licm3 (tensor-op OP_HOIST_CONTIG_FLOAT var(m#2)))
            (def $licm4 (tensor-op META_DIM var(m#2) 1:int))
            (for-range r#2 ..< 0:int (tensor-op META_DIM var(m#2) 0:int)
              (block
                (block
                  (def $licm5 var($licm3))
                  (for-range c#2 ..< 0:int var($licm4)
                    (block
                      (set acc#2 (+:float var(acc#2) (tensor-op OP_GET_HOISTED_FLOAT var($licm5) var(m#2) var(r#2) var(c#2) 1:int 3:int)))))))))
          var(acc#2)))
      (+:float var($try0) var($try1))) (call-fn sumView2D (tensor-op VIEW_SLICE var(base) 1:int 1:int 3:int)))
```

```hir
;; hir -O2 fn=checkViews
fn checkViews () -> float {pure unique}
  (def base (tensor-op FACTORY_OF 2:int 3:int 1.0:float 2.0:float 3.0:float 4.0:float 5.0:float 6.0:float))
  (+:float (block
      (def $try0
        (block
          (def m#1 (tensor-op VIEW_TRANSPOSE var(base) 0:int 1:int))
          (def acc#1 0.0:float)
          (block
            (def $licm0 (tensor-op OP_HOIST_CONTIG_FLOAT var(m#1)))
            (def $licm1 (tensor-op META_DIM var(m#1) 1:int))
            (for-range r#1 ..< 0:int (tensor-op META_DIM var(m#1) 0:int)
              (block
                (for-range c#1 ..< 0:int var($licm1)
                  (block
                    (set acc#1 (+:float var(acc#1) (tensor-op OP_GET_HOISTED_FLOAT var($licm0) var(m#1) var(r#1) var(c#1) 3:int 2:int))))))))
          var(acc#1)))
      (def $try1
        (block
          (def m#2 (tensor-op VIEW_SLICE var(base) 0:int 1:int 2:int))
          (def acc#2 0.0:float)
          (block
            (def $licm2 (tensor-op OP_HOIST_CONTIG_FLOAT var(m#2)))
            (def $licm3 (tensor-op META_DIM var(m#2) 1:int))
            (for-range r#2 ..< 0:int (tensor-op META_DIM var(m#2) 0:int)
              (block
                (for-range c#2 ..< 0:int var($licm3)
                  (block
                    (set acc#2 (+:float var(acc#2) (tensor-op OP_GET_HOISTED_FLOAT var($licm2) var(m#2) var(r#2) var(c#2) 1:int 3:int))))))))
          var(acc#2)))
      (+:float var($try0) var($try1))) (call-fn sumView2D (tensor-op VIEW_SLICE var(base) 1:int 1:int 3:int)))
```

## Mmap f32 fallback parity over BytesMappedRegion

```babble
def io = import("std/io")
def sumMmap = fn (t: tensor of (float, dyn)): float -> (
    var acc = 0.0f
    for i in 0..<t.dim(0) do (acc = acc + t.get(i))
    acc
)
def raw = (array of byte).of(byte(0), byte(0), byte(-128), byte(63), byte(0), byte(0), byte(32), byte(64))
def reg = io.BytesMappedRegion(freeze(move(raw)))
assert(sumMmap((tensor of (float, 2)).fromMmap(reg, 0L, "f32")) == 3.5f)
```

```hir
;; hir -O0 fn=sumMmap
fn sumMmap (t:obj) -> float {pure unique}
  (def acc 0.0:float)
  (for-range i ..< 0:int (tensor-op META_DIM var(t) 0:int)
    (block
      (set acc (+:float var(acc) (tensor-op OP_GET var(t) var(i))))))
  var(acc)
```

```hir
;; hir -O1 fn=sumMmap
fn sumMmap (t:obj) -> float {pure unique}
  (def acc 0.0:float)
  (block
    (def $licm0 (tensor-op OP_HOIST_CONTIG_FLOAT var(t)))
    (def $licm1 (tensor-op META_DIM var(t) 0:int))
    (for-range i ..< 0:int (tensor-op META_DIM var(t) 0:int)
      (block
        (set acc (+:float var(acc) (tensor-op OP_GET_HOISTED_FLOAT var($licm0) var(t) var(i) var($licm1)))))))
  var(acc)
```

```hir
;; hir -O2 fn=sumMmap
fn sumMmap (t:obj) -> float {pure unique}
  (def acc 0.0:float)
  (block
    (def $licm0 (tensor-op OP_HOIST_CONTIG_FLOAT var(t)))
    (def $licm1 (tensor-op META_DIM var(t) 0:int))
    (for-range i ..< 0:int (tensor-op META_DIM var(t) 0:int)
      (block
        (set acc (+:float var(acc) (tensor-op OP_GET_HOISTED_FLOAT var($licm0) var(t) var(i) var($licm1)))))))
  var(acc)
```

## Quantized Q8_0 mmap fallback parity

```skip
wasm: q8_0 mmap format is not supported in Wasm fromMmap
```

```babble
def io = import("std/io")
def sumQ8 = fn (t: tensor of (float, dyn)): float -> (
    var acc = 0.0f
    for i in 0..<t.dim(0) do (acc = acc + t.get(i))
    acc
)
def raw = array of byte (34)
raw.set(1, byte(0x3c))
for i in 0..<32 do (raw.set(2 + i, byte(1)))
def reg = io.BytesMappedRegion(freeze(move(raw)))
assert(sumQ8((tensor of (float, 32)).fromMmap(reg, 0L, "q8_0")) == 32.0f)
```

```hir
;; hir -O0 fn=sumQ8
fn sumQ8 (t:obj) -> float {pure unique}
  (def acc 0.0:float)
  (for-range i ..< 0:int (tensor-op META_DIM var(t) 0:int)
    (block
      (set acc (+:float var(acc) (tensor-op OP_GET var(t) var(i))))))
  var(acc)
```

```hir
;; hir -O1 fn=sumQ8
fn sumQ8 (t:obj) -> float {pure unique}
  (def acc 0.0:float)
  (block
    (def $licm0 (tensor-op OP_HOIST_CONTIG_FLOAT var(t)))
    (def $licm1 (tensor-op META_DIM var(t) 0:int))
    (for-range i ..< 0:int (tensor-op META_DIM var(t) 0:int)
      (block
        (set acc (+:float var(acc) (tensor-op OP_GET_HOISTED_FLOAT var($licm0) var(t) var(i) var($licm1)))))))
  var(acc)
```

```hir
;; hir -O2 fn=sumQ8
fn sumQ8 (t:obj) -> float {pure unique}
  (def acc 0.0:float)
  (block
    (def $licm0 (tensor-op OP_HOIST_CONTIG_FLOAT var(t)))
    (def $licm1 (tensor-op META_DIM var(t) 0:int))
    (for-range i ..< 0:int (tensor-op META_DIM var(t) 0:int)
      (block
        (set acc (+:float var(acc) (tensor-op OP_GET_HOISTED_FLOAT var($licm0) var(t) var(i) var($licm1)))))))
  var(acc)
```
