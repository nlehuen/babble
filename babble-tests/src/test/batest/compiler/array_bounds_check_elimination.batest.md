# Array Bounds-Check Elimination from Scalar Bounds

References: `BIP047-I1`, `BIP047-I2`, `BIP047-I3`, `BIP047-I4`, `org.babblelang.opt.hir.{HirSccpBounds,HirRangeBounds}`.

## Symbolic array BCE in counted for-loop

```babble
# skip interpreter-lean: unsupported: 'array'
def sumArrayFor = fn (a: array of int): int -> (
    var s = 0
    for i in 0..<a.size() do (
        s += a.get(i)
    )
    s
)
assert(sumArrayFor((array of int).of(10, 20, 30, 40)) == 100)
```

```hir
;; hir -O0 fn=sumArrayFor
fn sumArrayFor (a:obj) -> int {pure unique}
  (def s 0:int)
  (for-range i ..< 0:int (array-op SIZE var(a))
    (block
      (set s += (array-op GET var(a) var(i)))))
  var(s)
```

```hir
;; hir -O1 fn=sumArrayFor
fn sumArrayFor (a:obj) -> int {pure unique}
  (def s 0:int)
  (for-range i ..< 0:int (array-op SIZE var(a))
    (block
      (set s += (array-op GET var(a) var(i)))))
  var(s)
```

```hir
;; hir -O2 fn=sumArrayFor
fn sumArrayFor (a:obj) -> int {pure unique}
  (def s 0:int)
  (for-range i ..< 0:int (array-op SIZE var(a))
    (block
      (set s += (array-op GET var(a) var(i)))))
  var(s)
```

```wat
;; wat -O2 fn=sumArrayFor
(func $M0_fn1_sumArrayFor (type $t1) (param $a (ref null $Any)) (result i32)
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
    i32.const 0
    local.tee 1
    drop
    i32.const 0
    local.set 4
    local.get 0
    ref.cast (ref $IntArray)
    struct.get $IntArray 1
    array.len
    local.set 5
    ref.null $Any
    local.set 6
    block (result (ref null $Any))
      local.get 4
      local.get 5
      i32.lt_s
      if
        local.get 5
        i32.const 1
        i32.sub
        local.set 7
        local.get 4
        local.set 8
        loop
          block
            local.get 8
            local.tee 9
            drop
            local.get 1
            local.get 0
            ref.cast (ref $IntArray)
            struct.get $IntArray 1
            local.get 9
            array.get $I32Arr
            i32.add
            local.tee 1
            call $box_int
            local.set 6
          end
          local.get 8
          local.get 7
          i32.ne
          if
            local.get 8
            i32.const 1
            i32.add
            local.set 8
            br 1
          end
        end
      end
      local.get 6
    end
    drop
    local.get 1
  )
```

## Symbolic array BCE in while-loop

```babble
# skip interpreter-lean: unsupported: 'array'
def sumArrayWhile = fn (a: array of int): int -> (
    var i = 0
    var s = 0
    while i < a.size() do (
        s += a.get(i)
        i += 1
    )
    s
)
assert(sumArrayWhile((array of int).of(10, 20, 30, 40)) == 100)
```

```hir
;; hir -O0 fn=sumArrayWhile
fn sumArrayWhile (a:obj) -> int {pure unique}
  (def i 0:int)
  (def s 0:int)
  (while (<:bool var(i) (array-op SIZE var(a)))
    (block
      (set s += (array-op GET var(a) var(i)))
      (set i += 1:int)))
  var(s)
```

```hir
;; hir -O1 fn=sumArrayWhile
fn sumArrayWhile (a:obj) -> int {pure unique}
  (def i 0:int)
  (def s 0:int)
  (while (<:bool var(i) (array-op SIZE var(a)))
    (block
      (set s += (array-op GET var(a) var(i)))
      (set i += 1:int)))
  var(s)
```

```hir
;; hir -O2 fn=sumArrayWhile
fn sumArrayWhile (a:obj) -> int {pure unique}
  (def i 0:int)
  (def s 0:int)
  (while (<:bool var(i) (array-op SIZE var(a)))
    (block
      (set s += (array-op GET var(a) var(i)))
      (set i += 1:int)))
  var(s)
```

```wat
;; wat -O2 fn=sumArrayWhile
(func $M0_fn1_sumArrayWhile (type $t1) (param $a (ref null $Any)) (result i32)
    (local $v_i i32)
    (local $v_s i32)
    (local $v_$recurse (ref null $Any))
    (local $$stTmp i32)
    (local $$stTmp i32)
    (local $$whileRes (ref null $Any))
    (local $$stTmp i32)
    (local $$stTmp i32)
    i32.const 0
    local.tee 1
    drop
    i32.const 0
    local.tee 2
    drop
    ref.null $Any
    local.set 6
    block (result (ref null $Any))
      loop
        local.get 1
        local.get 0
        ref.cast (ref $IntArray)
        struct.get $IntArray 1
        array.len
        i32.lt_s
        if
          local.get 2
          local.get 0
          ref.cast (ref $IntArray)
          struct.get $IntArray 1
          local.get 1
          array.get $I32Arr
          i32.add
          local.tee 2
          drop
          local.get 1
          i32.const 1
          i32.add
          local.tee 1
          call $box_int
          local.set 6
          br 1
        end
      end
      local.get 6
    end
    drop
    local.get 2
  )
```

## Same-size array copy elides negative-size check and bounds checks

```babble
# skip interpreter-lean: unsupported: 'array'
def copySameSize = fn (a: array of int): array of int -> (
    def dst = (array of int)(a.size())
    for i in 0..<a.size() do (
        dst.set(i, a.get(i))
    )
    dst
)
def cp = copySameSize((array of int).of(10, 20, 30, 40))
assert(cp.size() == 4 and cp.get(3) == 40)
```

```hir
;; hir -O0 fn=copySameSize
fn copySameSize (a:obj) -> obj {pure unique}
  (def dst (array-new SIZE (array-op SIZE var(a))))
  (for-range i ..< 0:int (array-op SIZE var(a))
    (block
      (array-op SET var(dst) var(i) (array-op GET var(a) var(i)))))
  var(dst)
```

```hir
;; hir -O1 fn=copySameSize
fn copySameSize (a:obj) -> obj {pure unique}
  (def dst (array-new SIZE (array-op SIZE var(a))))
  (for-range i ..< 0:int (array-op SIZE var(a))
    (block
      (array-op SET var(dst) var(i) (array-op GET var(a) var(i)))))
  var(dst)
```

```hir
;; hir -O2 fn=copySameSize
fn copySameSize (a:obj) -> obj {pure unique}
  (block
    (def $cse0 (array-op SIZE var(a)))
    (def dst (array-new SIZE var($cse0)))
    (array-op COPY var(dst) 0:int var(a) 0:int var($cse0)))
  var(dst)
```

```wat
;; wat -O2 fn=copySameSize
(func $M0_fn1_copySameSize (type $t1) (param $a (ref null $Any)) (result (ref null $Any))
    (local $v_dst (ref null $Any))
    (local $v_$recurse (ref null $Any))
    (local $v_$cse0 i32)
    (local $$stTmp i32)
    (local $$stTmp (ref null $Any))
    local.get 0
    ref.cast (ref $IntArray)
    struct.get $IntArray 1
    array.len
    local.tee 3
    drop
    global.get $TD_int
    ref.as_non_null
    local.get 3
    array.new_default $I32Arr
    i32.const 0
    struct.new $IntArray
    local.tee 1
    drop
    local.get 1
    ref.cast (ref $IntArray)
    i32.const 0
    local.get 0
    ref.cast (ref $IntArray)
    i32.const 0
    local.get 3
    i32.const 4
    call $arr_copy_fwd_int
    ref.null $Any
    drop
    local.get 1
  )
```

## Modulo-wrapped array index proves in-bounds when array is non-empty

```babble
# skip interpreter-lean: unsupported: 'array'
def modWrap = fn (a: array of int, k: int): int -> (
    if a.size() > 0 then (a.get(k % a.size())) else (0)
)
def xs = (array of int).of(10, 20, 30, 40)
assert(modWrap(xs, -1) == 40 and modWrap(xs, 6) == 30)
assert(modWrap((array of int)(0), 5) == 0)
```

```hir
;; hir -O0 fn=modWrap
fn modWrap (a:obj, k:int) -> int {pure unique}
  (if (>:bool (array-op SIZE var(a)) 0:int) (block (array-op GET var(a) (%:int var(k) (array-op SIZE var(a))))) (block 0:int))
```

```hir
;; hir -O1 fn=modWrap
fn modWrap (a:obj, k:int) -> int {pure unique}
  (if (>:bool (array-op SIZE var(a)) 0:int) (array-op GET var(a) (%:int var(k) (array-op SIZE var(a)))) 0:int)
```

```hir
;; hir -O2 fn=modWrap
fn modWrap (a:obj, k:int) -> int {pure unique}
  (block
    (def $cse0 (array-op SIZE var(a)))
    (if (>:bool var($cse0) 0:int) (array-op GET var(a) (%:int var(k) var($cse0))) 0:int))
```

```wat
;; wat -O2 fn=modWrap
(func $M0_fn1_modWrap (type $t1) (param $a (ref null $Any)) (param $k i32) (result i32)
    (local $v_$recurse (ref null $Any))
    (local $v_$cse0 i32)
    (local $$stTmp i32)
    local.get 0
    ref.cast (ref $IntArray)
    struct.get $IntArray 1
    array.len
    local.tee 3
    drop
    local.get 3
    i32.const 0
    i32.gt_s
    if (result i32)
      local.get 0
      ref.cast (ref $IntArray)
      struct.get $IntArray 1
      local.get 1
      local.get 3
      i32.const 1
      call $floor_mod_i
      array.get $I32Arr
    else
      i32.const 0
    end
  )
```

## Array out-of-bounds still throws when upper bound is not proven

```babble
# skip interpreter-lean: unsupported: 'array'
def badGet = fn (a: array of int): int -> (a.get(a.size()))
badGet((array of int).of(1, 2, 3))
```

```error
java.lang.ArrayIndexOutOfBoundsException: Index 3 out of bounds for length 3
```

```hir
;; hir -O0 fn=badGet
fn badGet (a:obj) -> int {pure unique}
  (array-op GET var(a) (array-op SIZE var(a)))
```

```hir
;; hir -O1 fn=badGet
fn badGet (a:obj) -> int {pure unique}
  (array-op GET var(a) (array-op SIZE var(a)))
```

```hir
;; hir -O2 fn=badGet
fn badGet (a:obj) -> int {pure unique}
  (array-op GET var(a) (array-op SIZE var(a)))
```

## Axiom nonneg return bounds and intra-module inferred return bounds

```babble
# skip babblebabble: expects front-end warnings
# skip interpreter-lean: unsupported: 'array'
def clampNonNeg = fn (x: int): int -> (
    if x < 0 then (return 0)
    x
)
def checkNonNeg = fn (s: string, xs: array of int, x: int): bool -> (
    def a = s.length() >= 0
    def b = xs.size() >= 0
    def c = clampNonNeg(x) >= 0
    a and b and c
)
assert(checkNonNeg("abc", (array of int).of(1, 2), -5))
```

```stderr
Warning: Redundant size comparison: s.length() is always >= 0
Warning: Redundant size comparison: xs.size() is always >= 0
```

```hir
;; hir -O0 fn=checkNonNeg
fn checkNonNeg (s:obj, xs:obj, x:int) -> bool {nothrow unique}
  (def a (>=:bool (jcall String.length var(s)) 0:int))
  (def b (>=:bool (array-op SIZE var(xs)) 0:int))
  (def c (>=:bool (call-fn clampNonNeg var(x)) 0:int))
  (and (and var(a) var(b)) var(c))
```

```hir
;; hir -O1 fn=checkNonNeg
fn checkNonNeg (s:obj, xs:obj, x:int) -> bool {nothrow unique}
  (def a (>=:bool (jcall String.length var(s)) 0:int))
  (def b (>=:bool (array-op SIZE var(xs)) 0:int))
  (def c (>=:bool (call-fn clampNonNeg var(x)) 0:int))
  (and (and var(a) var(b)) var(c))
```

```hir
;; hir -O2 fn=checkNonNeg
fn checkNonNeg (s:obj, xs:obj, x:int) -> bool {nothrow unique}
  (>=:bool (jcall String.length var(s)) 0:int)
  (>=:bool (array-op SIZE var(xs)) 0:int)
  true:bool
```

## Equal length survives a branch that leaves both arrays alone

```babble
# skip interpreter-lean: unsupported: 'array'
def copyAfterIf = fn (a: array of int, c: bool): array of int -> (
    def dst = (array of int)(a.size())
    var s = 0
    if c then (s = 1) else (s = 2)
    for i in 0..<a.size() do ( dst.set(i, a.get(i) + s) )
    dst
)
assert(copyAfterIf((array of int).of(1, 2), true).get(1) == 3)
```

```hir
;; hir -O0 fn=copyAfterIf
fn copyAfterIf (a:obj, c:bool) -> obj {pure unique}
  (def dst (array-new SIZE (array-op SIZE var(a))))
  (def s 0:int)
  (if var(c) (block (set s 1:int)) (block (set s 2:int)))
  (for-range i ..< 0:int (array-op SIZE var(a))
    (block
      (array-op SET var(dst) var(i) (+:int (array-op GET var(a) var(i)) var(s)))))
  var(dst)
```

```hir
;; hir -O1 fn=copyAfterIf
fn copyAfterIf (a:obj, c:bool) -> obj {pure unique}
  (def dst (array-new SIZE (array-op SIZE var(a))))
  (if var(c) (set s 1:int) (set s 2:int))
  (for-range i ..< 0:int (array-op SIZE var(a))
    (block
      (array-op SET var(dst) var(i) (+:int (array-op GET var(a) var(i)) var(s)))))
  var(dst)
```

```hir
;; hir -O2 fn=copyAfterIf
fn copyAfterIf (a:obj, c:bool) -> obj {pure unique}
  (block
    (def $cse0 (array-op SIZE var(a)))
    (def dst (array-new SIZE var($cse0)))
    (if var(c) (set s 1:int) (set s 2:int))
    (for-range i ..< 0:int var($cse0)
      (block
        (array-op SET var(dst) var(i) (+:int (array-op GET var(a) var(i)) var(s))))))
  var(dst)
```

```wat
;; wat -O2 fn=copyAfterIf
(func $M0_fn1_copyAfterIf (type $t1) (param $a (ref null $Any)) (param $c i32) (result (ref null $Any))
    (local $v_dst (ref null $Any))
    (local $v_s i32)
    (local $v_$recurse (ref null $Any))
    (local $v_$cse0 i32)
    (local $$stTmp i32)
    (local $$stTmp (ref null $Any))
    (local $$stTmp i32)
    (local $$stTmp i32)
    (local $$rStart i32)
    (local $$rEnd i32)
    (local $$forRes (ref null $Any))
    (local $$rLast i32)
    (local $$rIdx i32)
    (local $v_i i32)
    (local $$stTmp i32)
    (local $$awrap (ref null $IntArray))
    (local $$arr (ref null $I32Arr))
    (local $$idx i32)
    (local $$val i32)
    local.get 0
    ref.cast (ref $IntArray)
    struct.get $IntArray 1
    array.len
    local.tee 5
    drop
    global.get $TD_int
    ref.as_non_null
    local.get 5
    array.new_default $I32Arr
    i32.const 0
    struct.new $IntArray
    local.tee 2
    drop
    local.get 1
    if
      i32.const 1
      local.tee 3
      drop
    else
      i32.const 2
      local.tee 3
      drop
    end
    i32.const 0
    local.set 10
    local.get 5
    local.set 11
    ref.null $Any
    local.set 12
    block (result (ref null $Any))
      local.get 10
      local.get 11
      i32.lt_s
      if
        local.get 11
        i32.const 1
        i32.sub
        local.set 13
        local.get 10
        local.set 14
        loop
          block
            local.get 14
            local.tee 15
            drop
            local.get 2
            ref.cast (ref $IntArray)
            local.tee 17
            struct.get $IntArray 1
            local.set 18
            local.get 15
            local.set 19
            local.get 0
            ref.cast (ref $IntArray)
            struct.get $IntArray 1
            local.get 15
            array.get $I32Arr
            local.get 3
            i32.add
            local.set 20
            local.get 18
            ref.as_non_null
            local.get 19
            local.get 20
            array.set $I32Arr
            ref.null $Any
            local.set 12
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
      local.get 12
    end
    drop
    local.get 2
  )
```

## An array rebuilt at its own size keeps indexing by its new length

```babble
# skip interpreter-lean: unsupported: 'array'
def regrow = fn (a: mut array of int): int -> (
    var d = a
    d = (array of int)(d.size())
    for i in 0..<d.size() do ( d.set(i, i) )
    d.get(d.size() - 1)
)
assert(regrow((array of int).of(5, 6, 7)) == 2)
```

```hir
;; hir -O0 fn=regrow
fn regrow (a:obj) -> int {unique}
  (def d var(a))
  (set d (array-new SIZE (array-op SIZE var(d))))
  (for-range i ..< 0:int (array-op SIZE var(d))
    (block
      (array-op SET var(d) var(i) var(i))))
  (array-op GET var(d) (-:int (array-op SIZE var(d)) 1:int))
```

```hir
;; hir -O1 fn=regrow
fn regrow (a:obj) -> int {unique}
  (def d var(a))
  (set d (array-new SIZE (array-op SIZE var(d))))
  (for-range i ..< 0:int (array-op SIZE var(d))
    (block
      (array-op SET var(d) var(i) var(i))))
  (array-op GET var(d) (-:int (array-op SIZE var(d)) 1:int))
```

```hir
;; hir -O2 fn=regrow
fn regrow (a:obj) -> int {unique}
  (set d (array-new SIZE (array-op SIZE var(a))))
  (block
    (def $cse0 (array-op SIZE var(d)))
    (for-range i ..< 0:int var($cse0)
      (block
        (array-op SET var(d) var(i) var(i))))
    (array-op GET var(d) (-:int var($cse0) 1:int)))
```
