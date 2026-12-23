# `-O2` `std/func` `Seq` pipeline fusion (`BIP051-D11`, `BIP042`)

References: BIP051-I3, BIP042-I3, org.babblelang.opt.hir.HirStdFuncRewriter

```skip
interpreter-lean: stuck: No such name: import; unsupported: 'list'
```

## Fused `filter -> map -> filter -> reduce` over counted range

```babble
def func = import("std/func")
def run = fn (hi: int): int -> (
    func.seq(0..hi)
        .filter(fn (x: int): bool -> (x % 2 == 0))
        .map(fn (x: int): int -> (x * 3 + 1))
        .filter(fn (y: int): bool -> (y < 100))
        .reduce(0, fn associative (a: int, b: int): int -> (a + b))
)
assert(run(100) == 833)
```

```hir
;; hir -O0 fn=run
fn run (hi:int) -> int {pure unique}
  (call (select (call-method (call (select (call-method (call (overload-select #0 (export name(func).seq)) (range .. 0:int var(hi))).filter (fn-ref <anon#0>)).map) (fn-ref <anon#1>)).filter (fn-ref <anon#2>)).reduce) 0:int (fn-ref <anon#3>))
```

```hir
;; hir -O1 fn=run
fn run (hi:int) -> int {pure unique}
  (call (select (call-method (call (select (call-method (call (overload-select #0 (export name(func).seq)) (range .. 0:int var(hi))).filter (fn-ref <anon#0>)).map) (fn-ref <anon#1>)).filter (fn-ref <anon#2>)).reduce) 0:int (fn-ref <anon#3>))
```

```hir
;; hir -O2 fn=run
fn run (hi:int) -> int {pure unique}
  (block
    (def $seqAcc#0 0:int)
    (for-range $seqEl#1 .. 0:int var(hi)
      (block
        (if (==:bool (%:int var($seqEl#1) 2:int) 0:int)
          (block
            (def $seqMap#2 (+:int (*:int var($seqEl#1) 3:int) 1:int))
            (if (<:bool var($seqMap#2) 100:int) (set $seqAcc#0 (+:int var($seqAcc#0) var($seqMap#2))))))))
    var($seqAcc#0))
```

## Fused `distinct`, `drop`, `take`, `toList`, `toSet`, `count`

```babble
def func = import("std/func")
def run = fn (): int -> (
    def a = func.seq(list(1, 2, 1, 3, 2, 4)).distinct().drop(1).take(2).toList()
    def b = func.seq(0..<10).filter(fn (x: int): bool -> (x % 2 == 0)).toSet()
    def c = func.seq(1..20).dropWhile(fn (x: int): bool -> (x < 5)).takeWhile(fn (x: int): bool -> (x < 10)).count()
    a.size() + b.size() + c
)
assert(run() == 12)
```

```hir
;; hir -O0 fn=run
fn run () -> int {pure unique}
  (def a (call-method (call-method (call-method (call-method (call (overload-select #0 (export name(func).seq)) (core-new list 1:int 2:int 1:int 3:int 2:int 4:int)).distinct).drop 1:int).take 2:int).toList))
  (def b (call-method (call-method (call (overload-select #0 (export name(func).seq)) (range ..< 0:int 10:int)).filter (fn-ref <anon#0>)).toSet))
  (def c (call-method (call-method (call-method (call (overload-select #0 (export name(func).seq)) (range .. 1:int 20:int)).dropWhile (fn-ref <anon#1>)).takeWhile (fn-ref <anon#2>)).count))
  (+:int (+:int (jcall List.size var(a)) (jcall Set.size var(b))) var(c))
```

```hir
;; hir -O1 fn=run
fn run () -> int {pure unique}
  (def a (call-method (call-method (call-method (call-method (call (overload-select #0 (export name(func).seq)) (core-new list 1:int 2:int 1:int 3:int 2:int 4:int)).distinct).drop 1:int).take 2:int).toList))
  (def b (call-method (call-method (call (overload-select #0 (export name(func).seq)) (range ..< 0:int 10:int)).filter (fn-ref <anon#0>)).toSet))
  (def c (call-method (call-method (call-method (call (overload-select #0 (export name(func).seq)) (range .. 1:int 20:int)).dropWhile (fn-ref <anon#1>)).takeWhile (fn-ref <anon#2>)).count))
  (+:int (+:int (jcall List.size var(a)) (jcall Set.size var(b))) var(c))
```

```hir
;; hir -O2 fn=run
fn run () -> int {pure unique}
  (block
    (def a
      (block
        (def $seqSrc#0 (core-new list 1:int 2:int 1:int 3:int 2:int 4:int))
        (def $seqSeen#1 (core-new set))
        (def $seqCnt#2 1:int)
        (def $seqCnt#3 2:int)
        (def $seqList#4 (core-new list))
        (for $seqEl#5 in var($seqSrc#0)
          (block
            (if (jcall Set.add var($seqSeen#1) var($seqEl#5))
              (if (>:bool var($seqCnt#2) 0:int)
                (set $seqCnt#2 0:int)
                (block
                  (if (<=:bool var($seqCnt#3) 0:int) (break))
                  (set $seqCnt#3 (-:int var($seqCnt#3) 1:int))
                  (jcall List.add var($seqList#4) var($seqEl#5)))))))
        var($seqList#4)))
    (def b
      (block
        (def $seqSet#6 (core-new set))
        (for-range $seqEl#7 ..< 0:int 10:int
          (block
            (if (==:bool (%:int var($seqEl#7) 2:int) 0:int) (jcall Set.add var($seqSet#6) (box var($seqEl#7))))))
        var($seqSet#6)))
    (def c
      (block
        (def $seqDrop#8 true:bool)
        (def $seqCount#9 0:int)
        (for-range $seqEl#10 .. 1:int 20:int
          (block
            (if var($seqDrop#8) (if (<:bool var($seqEl#10) 5:int) (continue) (set $seqDrop#8 false:bool)))
            (if (<:bool var($seqEl#10) 10:int) (set $seqCount#9 (+:int var($seqCount#9) 1:int)) (break))))
        var($seqCount#9))))
  (+:int (+:int (jcall List.size var(a)) (jcall Set.size var(b))) var(c))
```

## Fused short-circuit terminals `any`, `all`, `none`, `first`, `find`

```babble
def f = import("std/func")
def run = fn (): bool -> (
    def a = f.seq(1..99).filter(fn (x: int): bool -> (x > 50)).first()
    def b = f.seq(1..99).find(fn (x: int): bool -> (x * x == 49))
    a == 51 and b == 7 and f.seq(1..9).any(fn (x: int): bool -> (x == 8)) and
        f.seq(1..9).all(fn (x: int): bool -> (x > 0)) and
        f.seq(1..9).none(fn (x: int): bool -> (x < 0))
)
assert(run())
```

```hir
;; hir -O0 fn=run
fn run () -> bool {pure unique}
  (def a (call-method (call-method (call (overload-select #0 (export name(f).seq)) (range .. 1:int 99:int)).filter (fn-ref <anon#0>)).first))
  (def b (call-method (call (overload-select #0 (export name(f).seq)) (range .. 1:int 99:int)).find (fn-ref <anon#1>)))
  (and (and (and (and (==:bool var(a) 51:int) (==:bool var(b) 7:int)) (call-method (call (overload-select #0 (export name(f).seq)) (range .. 1:int 9:int)).any (fn-ref <anon#2>))) (call-method (call (overload-select #0 (export name(f).seq)) (range .. 1:int 9:int)).all (fn-ref <anon#3>))) (call-method (call (overload-select #0 (export name(f).seq)) (range .. 1:int 9:int)).none (fn-ref <anon#4>)))
```

```hir
;; hir -O1 fn=run
fn run () -> bool {pure unique}
  (def a (call-method (call-method (call (overload-select #0 (export name(f).seq)) (range .. 1:int 99:int)).filter (fn-ref <anon#0>)).first))
  (def b (call-method (call (overload-select #0 (export name(f).seq)) (range .. 1:int 99:int)).find (fn-ref <anon#1>)))
  (and (and (and (and (==:bool var(a) 51:int) (==:bool var(b) 7:int)) (call-method (call (overload-select #0 (export name(f).seq)) (range .. 1:int 9:int)).any (fn-ref <anon#2>))) (call-method (call (overload-select #0 (export name(f).seq)) (range .. 1:int 9:int)).all (fn-ref <anon#3>))) (call-method (call (overload-select #0 (export name(f).seq)) (range .. 1:int 9:int)).none (fn-ref <anon#4>)))
```

```hir
;; hir -O2 fn=run
fn run () -> bool {pure unique}
  (block
    (def a
      (block
        (def $seqFound#0 null)
        (for-range $seqEl#1 .. 51:int 99:int
          (block
            (set $seqFound#0 (box var($seqEl#1)))
            (break)))
        var($seqFound#0)))
    (def b
      (block
        (def $seqFound#2 null)
        (for-range $seqEl#3 .. 1:int 99:int
          (block
            (if (==:bool (*:int var($seqEl#3) var($seqEl#3)) 49:int)
              (block
                (set $seqFound#2 (box var($seqEl#3)))
                (break)))))
        var($seqFound#2)))
    (and (and (and (and (==:bool var(a) 51:int) (==:bool var(b) 7:int)) (block
            (def $seqAny#4 false:bool)
            (for-range $seqEl#5 .. 1:int 9:int
              (block
                (if (==:bool var($seqEl#5) 8:int)
                  (block
                    (set $seqAny#4 true:bool)
                    (break)))))
            var($seqAny#4))) (block
          (for-range $seqEl#7 .. 1:int 9:int
            (block
              null))
          true:bool)) (block
        (for-range $seqEl#9 .. 1:int 9:int
          (block
            null))
        true:bool)))
```
