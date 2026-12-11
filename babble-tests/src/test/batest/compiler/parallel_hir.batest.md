# HIR lowering and optimization for parallel fork-join

References: `BIP043-I4` (`HirExpr.Parallel`, `HirBuilder.lowerParallelExpr`, `HirEmitter` / `ParallelEmitter`, and deterministic sequential Wasm lowering).

## Parallel fork-join HIR structure

```babble
;; skip interpreter-lean: unsupported: 'parallel'
def compute = fn (x: int): int -> (
    parallel (
        def a = x + 1
        def b = x * 2
    ) then (
        a + b
    )
)
assert(compute(10) == 31)
```

```hir
;; hir -O0 fn=compute
fn compute (x:int) -> int {nothrow unique}
  (parallel
    (branch a (+:int var(x) 1:int))
    (branch b (*:int var(x) 2:int))
    (then
      (+:int var(a) var(b))))
```

```hir
;; hir -O1 fn=compute
fn compute (x:int) -> int {nothrow unique}
  (parallel
    (branch a (+:int var(x) 1:int))
    (branch b (*:int var(x) 2:int))
    (then
      (+:int var(a) var(b))))
```

```hir
;; hir -O2 fn=compute
fn compute (x:int) -> int {nothrow unique}
  (parallel
    (branch a (+:int var(x) 1:int))
    (branch b (*:int var(x) 2:int))
    (then
      (+:int var(a) var(b))))
```
