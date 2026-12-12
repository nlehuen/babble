# Bounded Scalar Lowering and CVRP Seeding

References: `BIP047-I7`, `org.babblelang.opt.hir.{HirSccpPass,HirSccpBounds}`, `org.babblelang.analysis.LoweringAnalyzer`.

## Parameter bounds seed CVRP and fold redundant comparisons at -O2

```babble
def step = fn (a: int(>= 0), b: int(1..10)): int -> (
    def ok = a >= 0 and b > 0 and b <= 10
    if ok then (a // b + a mod b) else (-1)
)
assert(step(17, 5) == 5 and step(0, 10) == 0)
```

```hir
;; hir -O0 fn=step
fn step (a:int, b:int) -> int {nothrow unique}
  (def ok (and (and (>=:bool var(a) 0:int) (>:bool var(b) 0:int)) (<=:bool var(b) 10:int)))
  (if var(ok) (block (+:int (//:int var(a) var(b)) (mod:int var(a) var(b)))) (block -1:int))
```

```hir
;; hir -O1 fn=step
fn step (a:int, b:int) -> int {nothrow unique}
  (def ok (and (and (>=:bool var(a) 0:int) (>:bool var(b) 0:int)) (<=:bool var(b) 10:int)))
  (if var(ok) (+:int (//:int var(a) var(b)) (mod:int var(a) var(b))) -1:int)
```

```hir
;; hir -O2 fn=step
fn step (a:int, b:int) -> int {nothrow unique}
  (+:int (//:int var(a) var(b)) (mod:int var(a) var(b)))
```

## Runtime bounded casts seed CVRP bounds after the check at -O2

```babble
;; skip interpreter-lean: unsupported: 'as'
def castStep = fn (x: any): int -> (
    def b = x as int(1..10)
    if b > 0 and b <= 10 then (100 // b) else (-1)
)
assert(castStep(5) == 20 and castStep(byte(4)) == 25)
```

```hir
;; hir -O0 fn=castStep
fn castStep (x:obj) -> int {pure unique}
  (def b (as var(x) bounded|int(1..10)|int:1..10))
  (if (and (>:bool var(b) 0:int) (<=:bool var(b) 10:int)) (block (//:int 100:int var(b))) (block -1:int))
```

```hir
;; hir -O1 fn=castStep
fn castStep (x:obj) -> int {pure unique}
  (def b (as var(x) bounded|int(1..10)|int:1..10))
  (if (and (>:bool var(b) 0:int) (<=:bool var(b) 10:int)) (//:int 100:int var(b)) -1:int)
```

```hir
;; hir -O2 fn=castStep
fn castStep (x:obj) -> int {pure unique}
  (def b (as var(x) bounded|int(1..10)|int:1..10))
  (//:int 100:int var(b))
```
