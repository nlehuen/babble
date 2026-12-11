# ProvenConvert promotion, loop stack normalization, and external ThisFieldAssign HIR

References: `BIP064` (`HirExpr.ProvenConvert`, `HirTryNormalize`, `HirBuilder.lowerFieldWrite`, `AeGraphMemoryAndCalls`).

## Sign-extension shift-pair elision and mask bounds promote Convert to ProvenConvert

```babble
;; skip interpreter-lean: unsupported: type byte
def narrowOps = fn (x: int, lx: long, y: int): int -> (
    def b: byte = byte((x << 24) >> 24)
    def lo: int = int((lx << 32) >> 32)
    def ch: char = char(x & 65535)
    def chk: byte = byte(y)
    int(b) + lo + int(ch) + int(chk)
)
assert(narrowOps(255, 4294967295L, 10) == 263)
```

```hir
;; hir -O0 fn=narrowOps
fn narrowOps (x:int, lx:long, y:int) -> int {pure unique}
  (def b (convert.checked[byte] (>>:int (<<:int var(x) 24:int) 24:int)))
  (def lo (convert.checked[int] (>>:long (<<:long var(lx) 32:int) 32:int)))
  (def ch (convert.checked[char] (&:int var(x) 65535:int)))
  (def chk (convert.checked[byte] var(y)))
  (+:int (+:int (+:int (proven-convert[int] var(b)) var(lo)) (proven-convert[int] var(ch))) (proven-convert[int] var(chk)))
```

```hir
;; hir -O1 fn=narrowOps
fn narrowOps (x:int, lx:long, y:int) -> int {pure unique}
  (def b (proven-convert[byte] var(x)))
  (def lo (proven-convert[int] var(lx)))
  (def ch (proven-convert[char] (&:int var(x) 65535:int)))
  (def chk (convert.checked[byte] var(y)))
  (+:int (+:int (+:int (proven-convert[int] var(b)) var(lo)) (proven-convert[int] var(ch))) (proven-convert[int] var(chk)))
```

```hir
;; hir -O2 fn=narrowOps
fn narrowOps (x:int, lx:long, y:int) -> int {pure unique}
  (def b (proven-convert[byte] var(x)))
  (def lo (proven-convert[int] var(lx)))
  (def ch (proven-convert[char] (&:int var(x) 65535:int)))
  (def chk (convert.checked[byte] var(y)))
  (+:int (+:int (+:int (proven-convert[int] var(b)) var(lo)) (proven-convert[int] var(ch))) (proven-convert[int] var(chk)))
```

## HirTryNormalize spills live stack LHS across nested while loop

```babble
def addLoop = fn (base: int, n: int): int -> (
    base + (var i = 0; var s = 0; while i < n then (s += i; i += 1); s)
)
assert(addLoop(10, 4) == 16)
```

```hir
;; hir -O0 fn=addLoop
fn addLoop (base:int, n:int) -> int {nothrow unique}
  (block
    (def $try0 var(base))
    (def $try1
      (block
        (def i 0:int)
        (def s 0:int)
        (while (<:bool var(i) var(n))
          (block
            (set s += var(i))
            (set i += 1:int)))
        var(s)))
    (+:int var($try0) var($try1)))
```

```hir
;; hir -O1 fn=addLoop
fn addLoop (base:int, n:int) -> int {nothrow unique}
  (block
    (def $try0 var(base))
    (def $try1
      (block
        (def i 0:int)
        (def s 0:int)
        (while (<:bool var(i) var(n))
          (block
            (set s += var(i))
            (set i += 1:int)))
        var(s)))
    (+:int var($try0) var($try1)))
```

```hir
;; hir -O2 fn=addLoop
fn addLoop (base:int, n:int) -> int {nothrow unique}
  (block
    (def $try0 var(base))
    (def $try1
      (block
        (def i 0:int)
        (def s 0:int)
        (while (<:bool var(i) var(n))
          (block
            (set s += var(i))
            (set i += 1:int)))
        var(s)))
    (+:int var($try0) var($try1)))
```

## External ThisFieldAssign lowers directly and forwards at -O2

```babble
def Cell = class () (
    var v: int = 0
)
def writeRead = fn (c: mut Cell, x: int): int -> (
    c.v = x
    c.v + 1
)
assert(writeRead(Cell(), 41) == 42)
```

```hir
;; hir -O0 fn=writeRead
fn writeRead (c:obj, x:int) -> int {nothrow unique}
  (set-this-field var(c).v var(x))
  (+:int (get-field var(c).v) 1:int)
```

```hir
;; hir -O1 fn=writeRead
fn writeRead (c:obj, x:int) -> int {nothrow unique}
  (set-this-field var(c).v var(x))
  (+:int (get-field var(c).v) 1:int)
```

```hir
;; hir -O2 fn=writeRead
fn writeRead (c:obj, x:int) -> int {nothrow unique}
  (set-this-field var(c).v var(x))
  (+:int var(x) 1:int)
```
