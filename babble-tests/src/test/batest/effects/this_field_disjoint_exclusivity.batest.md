# Field-disjoint this exclusivity and constructor closure hints (BIP101)

References: `BIP101-D4` (`CallableSummary.ThisFieldFootprint`, `CallTransfer`, `InitEffectAnalyzer`, `AliasHeap.readField` private-field aliasing fix, and `CapabilityHints` inside `init`).

```babble
# babble preamble
def apply = fn calling f (xs: map of (string, int), f: fn (int): void): void -> (
    for ent in xs.entrySet() do (f(ent.getValue()))
)
def each = fn calling f (n: int, f: fn (int): void): void -> (
    for i in 0..<n do (f(i))
)
```

```skip
interpreter-lean: preamble uses map
```

## Direct method call passes one field while mutating a disjoint private field

```babble
def Acc = class () (
    private def nums: mut list of int = list(10, 20)
    private def cache: mut map of (int, int) = map()
    private def put = fn mut (k: int, v: int): void -> (this.cache.put(k, v))
    def run = fn mut (): int -> (
        for i in 0..<this.nums.size() do (this.put(i, this.nums.get(i)))
        this.cache.get(0)! + this.cache.get(1)!
    )
)
assert(Acc().run() == 30)
```

## Synchronous HOF passes one private map while fn mut closure mutates a disjoint private map

```babble
def Engine = class () (
    private def sums: mut map of (string, int) = map()
    private def cache: mut map of (int, int) = map()
    private def eval = fn mut (v: int): void -> (this.cache.put(v, v * 2))
    def run = fn mut (): int -> (
        this.sums.put("a", 10)
        apply(this.sums, fn mut (v: int) -> (this.eval(v)))
        this.cache.get(10)!
    )
)
assert(Engine().run() == 20)
```

## Soundness: synchronous HOF rejects fn mut closure mutating the same private map

```babble
# skip babblebabble: accepts an invalid program
def Bad = class () (
    private def summaries: mut map of (string, int) = map()
    private def poison = fn mut (v: int): void -> (this.summaries.put("x", v))
    def run = fn mut (): void -> (
        this.summaries.put("a", 1)
        apply(this.summaries, fn mut (v: int) -> (this.poison(v)))
    )
)
```

```diagnostic
error[E0306]: Exclusivity error: mut target this.summaries aliases argument this.summaries
  --> <input>:12:31
   |
12 |         apply(this.summaries, fn mut (v: int) -> (this.poison(v)))
   |                               ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Soundness: coarse whole-this mutator still conflicts with encapsulated private field

```babble
# skip babblebabble: accepts an invalid program
def wipe = fn (b: mut Bad): void -> (b.clear())
def Bad = class () (
    private def xs: mut list of int = list(1, 2)
    def clear = fn mut (): void -> (this.xs.clear())
    private def touch = fn mut (items: list of int): int -> (
        wipe(this)
        items.size()
    )
    def run = fn mut (): int -> (this.touch(this.xs))
)
```

```diagnostic
error[E0306]: Exclusivity error: mut target this aliases argument this.xs
  --> <input>:15:45
   |
15 |     def run = fn mut (): int -> (this.touch(this.xs))
   |                                             ^^^^^^^
```

## A fn mut closure mutates this inside an init constructor via a synchronous HOF

```babble
def Counter = class () (
    var total: int = 0
    private def add = fn mut (i: int): void -> (this.total += i)
    init (n: int) -> (
        each(n, fn mut (i: int) -> (this.add(i)))
    )
)
assert(Counter(5).total == 10)
```

## Hint: plain closure mutating this inside init suggests fn mut

```babble
# skip babblebabble: reports a different diagnostic
def Counter = class () (
    var total: int = 0
    private def add = fn mut (i: int): void -> (this.total += i)
    init (n: int) -> (
        each(n, fn (i: int) -> (this.add(i)))
    )
)
```

```diagnostic
error[E0403]: Constructor violates pure guarantee (performs I/O or external mutation): mark init as io
  --> <input>:10:5
   |
10 | |     init (n: int) -> (
11 | |         each(n, fn (i: int) -> (this.add(i)))
12 | |     )
   | |^

error[E0306]: Cannot call mut method on const borrowed value
  --> <input>:11:33
   |
11 |         each(n, fn (i: int) -> (this.add(i)))
   |                                 ^^^^^^^^^^^
   |
   = help: write 'fn mut' on this closure to let it change 'this'
```
