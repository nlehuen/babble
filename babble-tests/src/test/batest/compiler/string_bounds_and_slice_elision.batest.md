# `-O2` `String` CVRP Bounds Transfer and `SliceOp.inBounds` Check Elision

References: `BIP096-I6`, `HirBoundsTransferStrings`, `HirRangeBounds`, `SccpFlowState`, `HirEffectRefinePass`, `JvmSliceEmitter`, `WasmSliceOpsGen`, `WasmLinearCompareAndSliceEmitter`.

```skip
interpreter-lean: unsupported: String methods and slice operations
```

## Multi-step String charAt margin guard promotes function to nothrow at -O2

```babble
def pairCode = fn (s: string, i: int(0..1_000_000)): int -> (
    if i + 2 <= s.length() then (
        int(s.charAt(i)) + int(s.charAt(i + 1))
    ) else (0)
)
assert(pairCode("ABCD", 1) == 66 + 67 and pairCode("A", 0) == 0)
```

```hir
;; hir -O0 fn=pairCode
fn pairCode (s:obj, i:int) -> int {pure unique}
  (if (<=:bool (+:int var(i) 2:int) (jcall String.length var(s))) (block (+:int (proven-convert[int] (jcall String.charAt var(s) var(i))) (proven-convert[int] (jcall String.charAt var(s) (+:int var(i) 1:int))))) (block 0:int))
```

```hir
;; hir -O1 fn=pairCode
fn pairCode (s:obj, i:int) -> int {pure unique}
  (if (<=:bool (+:int var(i) 2:int) (jcall String.length var(s))) (+:int (proven-convert[int] (jcall String.charAt var(s) var(i))) (proven-convert[int] (jcall String.charAt var(s) (+:int var(i) 1:int)))) 0:int)
```

```hir
;; hir -O2 fn=pairCode
fn pairCode (s:obj, i:int) -> int {nothrow unique}
  (if (<=:bool (+:int var(i) 2:int) (jcall String.length var(s))) (+:int (proven-convert[int] (jcall String.charAt var(s) var(i))) (proven-convert[int] (jcall String.charAt var(s) (+:int var(i) 1:int)))) 0:int)
```

## String isEmpty and minimum-length guards promote charAt and substring to nothrow at -O2

```babble
def unquote = fn (s: string): string -> (
    if not s.isEmpty() and s.length() >= 2 and s.charAt(0) == '"' then (
        s.substring(1, s.length() - 1)
    ) else (s.substring(0))
)
assert(unquote("\"hi\"") == "hi" and unquote("") == "")
```

```hir
;; hir -O0 fn=unquote
fn unquote (s:obj) -> obj {pure unique}
  (if (and (and (not (jcall String.isEmpty var(s))) (>=:bool (jcall String.length var(s)) 2:int)) (==:bool (jcall String.charAt var(s) 0:int) '\"')) (block (jcall String.substring var(s) 1:int (-:int (jcall String.length var(s)) 1:int))) (block (jcall String.substring var(s) 0:int)))
```

```hir
;; hir -O1 fn=unquote
fn unquote (s:obj) -> obj {pure unique}
  (if (and (and (not (jcall String.isEmpty var(s))) (>=:bool (jcall String.length var(s)) 2:int)) (==:bool (jcall String.charAt var(s) 0:int) '\"')) (jcall String.substring var(s) 1:int (-:int (jcall String.length var(s)) 1:int)) (jcall String.substring var(s) 0:int))
```

```hir
;; hir -O2 fn=unquote
fn unquote (s:obj) -> obj {nothrow unique}
  (if (and (and (not (jcall String.isEmpty var(s))) (>=:bool (jcall String.length var(s)) 2:int)) (==:bool (jcall String.charAt var(s) 0:int) '\"')) (jcall String.substring var(s) 1:int (-:int (jcall String.length var(s)) 1:int)) (jcall String.substring var(s) 0:int))
```

## Counted String loop promotes 1-arg and 2-arg substring with i + 1 to nothrow at -O2

```babble
def splitTotal = fn (s: string): int -> (
    var total = 0
    for i in 0..<s.length() do (
        total += s.substring(i, i + 1).length() + s.substring(i + 1).length()
    )
    total
)
assert(splitTotal("abc") == (1 + 2) + (1 + 1) + (1 + 0))
```

```hir
;; hir -O0 fn=splitTotal
fn splitTotal (s:obj) -> int {pure unique}
  (def total 0:int)
  (for-range i ..< 0:int (jcall String.length var(s))
    (block
      (set total += (+:int (jcall String.length (jcall String.substring var(s) var(i) (+:int var(i) 1:int))) (jcall String.length (jcall String.substring var(s) (+:int var(i) 1:int)))))))
  var(total)
```

```hir
;; hir -O1 fn=splitTotal
fn splitTotal (s:obj) -> int {pure unique}
  (def total 0:int)
  (for-range i ..< 0:int (jcall String.length var(s))
    (block
      (set total += (+:int (jcall String.length (jcall String.substring var(s) var(i) (+:int var(i) 1:int))) (jcall String.length (jcall String.substring var(s) (+:int var(i) 1:int)))))))
  var(total)
```

```hir
;; hir -O2 fn=splitTotal
fn splitTotal (s:obj) -> int {nothrow unique}
  (def total 0:int)
  (for-range i ..< 0:int (jcall String.length var(s))
    (block
      (block
        (def $cse0 (+:int var(i) 1:int))
        (set total += (+:int (jcall String.length (jcall String.substring var(s) var(i) var($cse0))) (jcall String.length (jcall String.substring var(s) var($cse0))))))))
  var(total)
```

## Constant String substring length and isEmpty fold at -O2

```babble
def constSubInfo = fn (): int -> (
    def s = "abcdef"
    def mid = s.substring(1, 5)
    if mid.isEmpty() then (0) else (mid.length())
)
assert(constSubInfo() == 4)
```

```hir
;; hir -O0 fn=constSubInfo
fn constSubInfo () -> int {pure unique}
  (def s "abcdef")
  (def mid (jcall String.substring var(s) 1:int 5:int))
  (if (jcall String.isEmpty var(mid)) (block 0:int) (block (jcall String.length var(mid))))
```

```hir
;; hir -O1 fn=constSubInfo
fn constSubInfo () -> int {pure unique}
  (def mid (jcall String.substring "abcdef" 1:int 5:int))
  (if (jcall String.isEmpty var(mid)) 0:int (jcall String.length var(mid)))
```

```hir
;; hir -O2 fn=constSubInfo
fn constSubInfo () -> int {nothrow unique}
  4:int
```

## SliceOp inBounds elides slice bounds checks in -O2 HIR and WAT

```babble
def bumpAndReadLE = fn (sl: mut slice of byte): int -> (
    for i in 0..<sl.size() do (
        sl.at(i) = byte.wrap(int(sl.at(i)) + 1)
    )
    if sl.size() >= 4 then (sl.getI32LE(0)) else (0)
)
def backing = (array of byte).of(10, 0, 0, 0, 0, 0)
assert(bumpAndReadLE(backing.sliceMut(1..<5)) == 0x0101_0101)
```

```hir
;; hir -O0 fn=bumpAndReadLE
fn bumpAndReadLE (sl:obj) -> int {unique}
  (for-range i ..< 0:int (slice-op SIZE var(sl))
    (block
      (block
        (def $atRecv var(sl))
        (def $atIdx var(i))
        (def $atVal (proven-convert[byte] (+:int (proven-convert[int] (slice-op GET var(sl) var(i))) 1:int)))
        (slice-op SET var($atRecv) var($atIdx) var($atVal))
        var($atVal))))
  (if (>=:bool (slice-op SIZE var(sl)) 4:int) (block (slice-op GET_I32_LE var(sl) 0:int)) (block 0:int))
```

```hir
;; hir -O1 fn=bumpAndReadLE
fn bumpAndReadLE (sl:obj) -> int {unique}
  (for-range i ..< 0:int (slice-op SIZE var(sl))
    (block
      (block
        (def $atRecv var(sl))
        (def $atIdx var(i))
        (def $atVal (proven-convert[byte] (+:int (proven-convert[int] (slice-op GET var(sl) var(i))) 1:int)))
        (slice-op SET var($atRecv) var($atIdx) var($atVal))
        var($atVal))))
  (if (>=:bool (slice-op SIZE var(sl)) 4:int) (slice-op GET_I32_LE var(sl) 0:int) 0:int)
```

```hir
;; hir -O2 fn=bumpAndReadLE
fn bumpAndReadLE (sl:obj) -> int {unique}
  (block
    (def $cse0 (slice-op SIZE var(sl)))
    (for-range i ..< 0:int var($cse0)
      (block
        (block
          (def $atVal (proven-convert[byte] (+:int (proven-convert[int] (slice-op GET var(sl) var(i))) 1:int)))
          (slice-op SET var(sl) var(i) var($atVal))
          var($atVal))))
    (if (>=:bool var($cse0) 4:int) (slice-op GET_I32_LE var(sl) 0:int) 0:int))
```

```wat
;; wat -O2 fn=bumpAndReadLE
(func $M0_fn1_bumpAndReadLE (type $t1) (param $sl (ref null $Any)) (result i32)
  (local $v_$cse0 i32)
  (local $$rStart i32)
  (local $$rEnd i32)
  (local $$rLast i32)
  (local $$rIdx i32)
  (local $v_i i32)
  (local $v_$atVal i32)
  (local $$sgSl (ref $Slice))
  (local $$sgIdx i32)
  (local $$ssSl (ref $Slice))
  (local $$ssIdx i32)
  (local $$ssVal i32)
  (local $$bsSl (ref $Slice))
  (local $$bsOff i32)
  (local $$bsArr (ref $I8Arr))
  (local $$bsAbs i32)
  local.get 0
  ref.cast (ref $Slice)
  struct.get $Slice 2
  local.set 1
  i32.const 0
  local.set 2
  local.get 1
  local.set 3
  block
    local.get 2
    local.get 3
    i32.lt_s
    if
      local.get 3
      i32.const 1
      i32.sub
      local.set 4
      local.get 2
      local.set 5
      loop
        block
          local.get 5
          local.set 6
          local.get 0
          ref.cast (ref $Slice)
          local.set 8
          local.get 6
          local.set 9
          local.get 8
          struct.get $Slice 0
          ref.cast (ref $ByteArray)
          struct.get $ByteArray 2
          local.get 8
          struct.get $Slice 1
          local.get 9
          local.get 8
          struct.get $Slice 3
          i32.mul
          i32.add
          array.get_s $I8Arr
          i32.const 1
          i32.add
          i32.extend8_s
          local.set 7
          local.get 0
          ref.cast (ref $Slice)
          local.set 10
          local.get 6
          local.set 11
          local.get 7
          local.set 12
          local.get 10
          struct.get $Slice 0
          ref.cast (ref $ByteArray)
          struct.get $ByteArray 2
          local.get 10
          struct.get $Slice 1
          local.get 11
          local.get 10
          struct.get $Slice 3
          i32.mul
          i32.add
          local.get 12
          array.set $I8Arr
        end
        local.get 5
        local.get 4
        i32.ne
        if
          local.get 5
          i32.const 1
          i32.add
          local.set 5
          br 1
        end
      end
    end
  end
  local.get 1
  i32.const 4
  i32.ge_s
  if (result i32)
    local.get 0
    ref.cast (ref $Slice)
    local.set 13
    i32.const 0
    local.set 14
    local.get 13
    struct.get $Slice 3
    i32.const 1
    i32.ne
    if
      global.get $S_1
      ref.as_non_null
      i32.const 5
      call $throw_java_rt
      unreachable
    end
    local.get 13
    struct.get $Slice 0
    ref.cast (ref $ByteArray)
    struct.get $ByteArray 2
    local.set 15
    local.get 13
    struct.get $Slice 1
    local.get 14
    i32.add
    local.set 16
    local.get 15
    local.get 16
    array.get_u $I8Arr
    local.get 15
    local.get 16
    i32.const 1
    i32.add
    array.get_u $I8Arr
    i32.const 8
    i32.shl
    i32.or
    local.get 15
    local.get 16
    i32.const 2
    i32.add
    array.get_u $I8Arr
    i32.const 16
    i32.shl
    i32.or
    local.get 15
    local.get 16
    i32.const 3
    i32.add
    array.get_u $I8Arr
    i32.const 24
    i32.shl
    i32.or
  else
    i32.const 0
  end
)
```

## Symbolic String substring end-at-length and empty range promote to nothrow at -O2

```babble
def subEnds = fn (s: string, i: int(0..1000)): int -> (
    def tail = s.substring(s.length())
    if i < s.length() then (
        s.substring(i, s.length()).length() + s.substring(i, i).length()
    ) else (tail.length())
)
assert(subEnds("abcd", 1) == 3 and subEnds("a", 5) == 0)
```

```hir
;; hir -O0 fn=subEnds
fn subEnds (s:obj, i:int) -> int {pure unique}
  (def tail (jcall String.substring var(s) (jcall String.length var(s))))
  (if (<:bool var(i) (jcall String.length var(s))) (block (+:int (jcall String.length (jcall String.substring var(s) var(i) (jcall String.length var(s)))) (jcall String.length (jcall String.substring var(s) var(i) var(i))))) (block (jcall String.length var(tail))))
```

```hir
;; hir -O1 fn=subEnds
fn subEnds (s:obj, i:int) -> int {pure unique}
  (def tail (jcall String.substring var(s) (jcall String.length var(s))))
  (if (<:bool var(i) (jcall String.length var(s))) (+:int (jcall String.length (jcall String.substring var(s) var(i) (jcall String.length var(s)))) (jcall String.length (jcall String.substring var(s) var(i) var(i)))) (jcall String.length var(tail)))
```

```hir
;; hir -O2 fn=subEnds
fn subEnds (s:obj, i:int) -> int {nothrow unique}
  (block
    (def $cse0 (jcall String.length var(s)))
    (def tail (jcall String.substring var(s) var($cse0)))
    (if (<:bool var(i) var($cse0)) (+:int (jcall String.length (jcall String.substring var(s) var(i) var($cse0))) (jcall String.length (jcall String.substring var(s) var(i) var(i)))) (jcall String.length var(tail))))
```

## Symbolic String substring commuted offset and length-minus-k promote to nothrow at -O2

```babble
def subMargin = fn (s: string, i: int(0..1000)): int -> (
    if i + 1 <= s.length() then (
        s.substring(i, 1 + i).length() + s.substring(1 + i).length() + s.substring(i, s.length() - 1).length()
    ) else (0)
)
assert(subMargin("abcd", 1) == 1 + 2 + 2 and subMargin("a", 5) == 0)
```

```hir
;; hir -O0 fn=subMargin
fn subMargin (s:obj, i:int) -> int {pure unique}
  (if (<=:bool (+:int var(i) 1:int) (jcall String.length var(s))) (block (+:int (+:int (jcall String.length (jcall String.substring var(s) var(i) (+:int 1:int var(i)))) (jcall String.length (jcall String.substring var(s) (+:int 1:int var(i))))) (jcall String.length (jcall String.substring var(s) var(i) (-:int (jcall String.length var(s)) 1:int))))) (block 0:int))
```

```hir
;; hir -O1 fn=subMargin
fn subMargin (s:obj, i:int) -> int {pure unique}
  (if (<=:bool (+:int var(i) 1:int) (jcall String.length var(s))) (+:int (+:int (jcall String.length (jcall String.substring var(s) var(i) (+:int var(i) 1:int))) (jcall String.length (jcall String.substring var(s) (+:int var(i) 1:int)))) (jcall String.length (jcall String.substring var(s) var(i) (-:int (jcall String.length var(s)) 1:int)))) 0:int)
```

```hir
;; hir -O2 fn=subMargin
fn subMargin (s:obj, i:int) -> int {nothrow unique}
  (block
    (def $cse0 (+:int var(i) 1:int))
    (def $cse1 (jcall String.length var(s)))
    (if (<=:bool var($cse0) var($cse1)) (+:int (+:int (jcall String.length (jcall String.substring var(s) var(i) var($cse0))) (jcall String.length (jcall String.substring var(s) var($cse0)))) (jcall String.length (jcall String.substring var(s) var(i) (-:int var($cse1) 1:int)))) 0:int))
```

## String isEmpty flow folding and bounded integral Math simplification at -O2

```babble
# skip wasm: not portable: java.lang.Math
# skip babblebabble: uses Java classes
def M = java.lang.Math
def strAndMath = fn (s: string, a: int(2..8), b: int(-9..-3)): int -> (
    def c0 = if "".isEmpty() and not "x".isEmpty() then (1) else (0)
    def c1 = if not s.isEmpty() then (if s.isEmpty() then (9) else (2)) else (0)
    c0 + c1 + M.abs(a) + M.abs(b) + M.min(a, 9) + M.max(a, 0)
)
assert(strAndMath("hi", 4, -5) == 20 and strAndMath("", 2, -3) == 10)
```

```hir
;; hir -O0 fn=strAndMath
fn strAndMath (s:obj, a:int, b:int) -> int {nothrow unique}
  (def c0 (if (and (jcall String.isEmpty "") (not (jcall String.isEmpty "x"))) (block 1:int) (block 0:int)))
  (def c1 (if (not (jcall String.isEmpty var(s))) (block (if (jcall String.isEmpty var(s)) (block 9:int) (block 2:int))) (block 0:int)))
  (+:int (+:int (+:int (+:int (+:int var(c0) var(c1)) (jcall Math.abs var(a))) (jcall Math.abs var(b))) (jcall Math.min var(a) 9:int)) (jcall Math.max var(a) 0:int))
```

```hir
;; hir -O1 fn=strAndMath
fn strAndMath (s:obj, a:int, b:int) -> int {nothrow unique}
  (def c1 (if (not (jcall String.isEmpty var(s))) (if (jcall String.isEmpty var(s)) 9:int 2:int) 0:int))
  (+:int (+:int (+:int (+:int (+:int var(c1) 1:int) (jcall Math.abs var(a))) (jcall Math.abs var(b))) (jcall Math.min var(a) 9:int)) (jcall Math.max var(a) 0:int))
```

```hir
;; hir -O2 fn=strAndMath
fn strAndMath (s:obj, a:int, b:int) -> int {nothrow unique}
  (def c1 (if (not (jcall String.isEmpty var(s))) 2:int 0:int))
  (+:int (+:int (+:int (+:int (+:int var(c1) 1:int) var(a)) (jcall Math.abs var(b))) var(a)) var(a))
```

## Constant negative Math.abs, second-operand Math.min, and non-var String substring at -O2

```babble
# skip wasm: not portable: java.lang.Math
# skip babblebabble: uses Java classes
def M = java.lang.Math
def mathEdges = fn (s: string, a: int(2..8), n: int(-5..-5), nl: long(-7L..-7L)): int -> (
    def sub = s.trim().substring(0).length() + int(M.abs(1.5))
    sub + M.abs(n) + int(M.abs(nl)) + M.min(9, a) + M.min(a, 5)
)
assert(mathEdges(" hi ", 4, -5, -7L) == 2 + 1 + 5 + 7 + 4 + 4)
```

```hir
;; hir -O0 fn=mathEdges
fn mathEdges (s:obj, a:int, n:int, nl:long) -> int {pure unique}
  (def sub (+:int (jcall String.length (jcall String.substring (jcall String.trim var(s)) 0:int)) (convert.checked[int] (jcall Math.abs 1.5:double))))
  (+:int (+:int (+:int (+:int var(sub) (jcall Math.abs var(n))) (convert.checked[int] (jcall Math.abs var(nl)))) (jcall Math.min 9:int var(a))) (jcall Math.min var(a) 5:int))
```

```hir
;; hir -O1 fn=mathEdges
fn mathEdges (s:obj, a:int, n:int, nl:long) -> int {pure unique}
  (def sub (+:int (jcall String.length (jcall String.substring (jcall String.trim var(s)) 0:int)) (convert.checked[int] (jcall Math.abs 1.5:double))))
  (+:int (+:int (+:int (+:int var(sub) (jcall Math.abs var(n))) (convert.checked[int] (jcall Math.abs var(nl)))) (jcall Math.min 9:int var(a))) (jcall Math.min var(a) 5:int))
```

```hir
;; hir -O2 fn=mathEdges
fn mathEdges (s:obj, a:int, n:int, nl:long) -> int {pure unique}
  (def sub (+:int (jcall String.length (jcall String.substring (jcall String.trim var(s)) 0:int)) (convert.checked[int] (jcall Math.abs 1.5:double))))
  (+:int (+:int (+:int var(sub) 12:int) var(a)) (jcall Math.min var(a) 5:int))
```

## Derived String isEmpty folding and same-length array margin propagation at -O2

```babble
def slm = fn (s: string, i: int(0..99)): int -> (
    def c = if not s.trim().isEmpty() and "a".substring(1, 1).isEmpty() and not "a".substring(0, 1).isEmpty() then (1) else (0)
    if i + 2 <= s.length() and i + 4 <= s.length() and i + 3 <= s.length() then (
        def a = array of int (s.length()); c + a.at(i + 1) + a.at(2)
    ) else (c)
)
assert(slm("abcd", 0) == 1 and slm(" ", 0) == 0)
```

```hir
;; hir -O0 fn=slm
fn slm (s:obj, i:int) -> int {pure unique}
  (def c (if (and (and (not (jcall String.isEmpty (jcall String.trim var(s)))) (jcall String.isEmpty (jcall String.substring "a" 1:int 1:int))) (not (jcall String.isEmpty (jcall String.substring "a" 0:int 1:int)))) (block 1:int) (block 0:int)))
  (if (and (and (<=:bool (+:int var(i) 2:int) (jcall String.length var(s))) (<=:bool (+:int var(i) 4:int) (jcall String.length var(s)))) (<=:bool (+:int var(i) 3:int) (jcall String.length var(s))))
    (block
      (def a (array-new SIZE (jcall String.length var(s))))
      (+:int (+:int var(c) (array-op GET var(a) (+:int var(i) 1:int))) (array-op GET var(a) 2:int)))
    (block var(c)))
```

```hir
;; hir -O1 fn=slm
fn slm (s:obj, i:int) -> int {pure unique}
  (def c (if (and (and (not (jcall String.isEmpty (jcall String.trim var(s)))) (jcall String.isEmpty (jcall String.substring "a" 1:int 1:int))) (not (jcall String.isEmpty (jcall String.substring "a" 0:int 1:int)))) 1:int 0:int))
  (if (and (and (<=:bool (+:int var(i) 2:int) (jcall String.length var(s))) (<=:bool (+:int var(i) 4:int) (jcall String.length var(s)))) (<=:bool (+:int var(i) 3:int) (jcall String.length var(s))))
    (block
      (def a (array-new SIZE (jcall String.length var(s))))
      (+:int (+:int var(c) (array-op GET var(a) (+:int var(i) 1:int))) (array-op GET var(a) 2:int)))
    var(c))
```

```hir
;; hir -O2 fn=slm
fn slm (s:obj, i:int) -> int {nothrow unique}
  (def c (if (and (and (jcall String.isEmpty (jcall String.substring "a" 1:int 1:int)) (not (jcall String.isEmpty (jcall String.trim var(s))))) (not (jcall String.isEmpty (jcall String.substring "a" 0:int 1:int)))) 1:int 0:int))
  (block
    (def $cse0 (jcall String.length var(s)))
    (if (and (and (<=:bool (+:int var(i) 2:int) var($cse0)) (<=:bool (+:int var(i) 4:int) var($cse0))) (<=:bool (+:int var(i) 3:int) var($cse0)))
      (block
        (def a (array-new SIZE var($cse0)))
        (+:int (+:int var(c) (array-op GET var(a) (+:int var(i) 1:int))) (array-op GET var(a) 2:int)))
      var(c)))
```

## Widened byte Math args, throwing Math peer args, and constant out-of-bounds String indices

```babble
# skip wasm: not portable: java.lang.Math
# skip babblebabble: uses Java classes
def M = java.lang.Math
def mOob = fn (bt: byte, a: int(2..8), d: int): string -> (
    def w = M.abs(bt) + M.min(bt, 200) + M.min(200, bt)
    def t = try (M.min(a, 1 // d) + M.min(1 // d, a)) catch _ (-1)
    def o = try ("" + "a".charAt(5) + "a".substring(5) + "a".substring(1, 0)) catch _ ("e")
    "" + w + "," + t + "," + o
)
assert(mOob(byte(3), 4, 0) == "9,-1,e")
```

```hir
;; hir -O0 fn=mOob
fn mOob (bt:byte, a:int, d:int) -> obj {nothrow unique}
  (def w (+:int (+:int (call (select name(M).abs) (widen[int] var(bt))) (call (select name(M).min) (widen[int] var(bt)) 200:int)) (call (select name(M).min) 200:int (widen[int] var(bt)))))
  (def t
    (try
      (block
        (+:int (jcall Math.min var(a) (//:int 1:int var(d))) (jcall Math.min (//:int 1:int var(d)) var(a))))
      (catch _#1
        -1:int)))
  (def o
    (try
      (block
        (+:obj (+:obj (+:obj "" (jcall String.charAt "a" 5:int)) (jcall String.substring "a" 5:int)) (jcall String.substring "a" 1:int 0:int)))
      (catch _#2
        "e")))
  (+:obj (+:obj (+:obj (+:obj (+:obj "" var(w)) ",") var(t)) ",") var(o))
```

```hir
;; hir -O1 fn=mOob
fn mOob (bt:byte, a:int, d:int) -> obj {nothrow unique}
  (def w (+:int (+:int (call (select name(M).abs) (widen[int] var(bt))) (call (select name(M).min) (widen[int] var(bt)) 200:int)) (call (select name(M).min) 200:int (widen[int] var(bt)))))
  (def t
    (try
      (block
        (+:int (jcall Math.min var(a) (//:int 1:int var(d))) (jcall Math.min (//:int 1:int var(d)) var(a))))
      (catch _#1
        -1:int)))
  (def o
    (try
      (block
        (+:obj (+:obj (+:obj "" (jcall String.charAt "a" 5:int)) (jcall String.substring "a" 5:int)) (jcall String.substring "a" 1:int 0:int)))
      (catch _#2
        "e")))
  (+:obj (+:obj (+:obj (+:obj (+:obj "" var(w)) ",") var(t)) ",") var(o))
```

```hir
;; hir -O2 fn=mOob
fn mOob (bt:byte, a:int, d:int) -> obj {nothrow unique}
  (block
    (def $cse0 (widen[int] var(bt)))
    (def w (+:int (+:int (call (select name(M).abs) var($cse0)) (call (select name(M).min) var($cse0) 200:int)) (call (select name(M).min) 200:int var($cse0)))))
  (def t
    (try
      (block
        (block
          (def $cse1 (//:int 1:int var(d)))
          (+:int (jcall Math.min var(a) var($cse1)) (jcall Math.min var($cse1) var(a)))))
      (catch _#1
        -1:int)))
  (def o
    (try
      (block
        (+:obj (+:obj (+:obj "" (jcall String.charAt "a" 5:int)) (jcall String.substring "a" 5:int)) (jcall String.substring "a" 1:int 0:int)))
      (catch _#2
        "e")))
  (+:obj (+:obj (+:obj (+:obj (+:obj "" var(w)) ",") var(t)) ",") var(o))
```
