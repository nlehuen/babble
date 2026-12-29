# Liveness-Guided Dead-Tensor Donation Soundness (`BIP092`)

Verifies that `JvmDeadTensorDonator` and `JvmDeadTensorOrigin` donate dead local tensors without
corrupting live view aliases, tuple destructuring, cross-module `const borrowed` vs view-returning
calls, `var` loop reassignments, sibling projections, or `try`/`catch`/`finally` unwind reads.

```babble
# babble module=tlib.ba
export def T4 = type tensor of (float, 4)

export def Scorer = interface (
    def score: fn (x: T4): float
)

export def ZeroScorer = record () implements Scorer (
    def score = fn (x: T4): float -> (x.get(0) * 0.0f)
)

export def sumBorrowed = fn (x: T4): float -> ((x * 2.0f).sum().item())

export def viewBorrowed = fn (x: shared tensor of (float, 2, 2)): shared tensor of (float, 2, 2) -> (
    x.transpose(0, 1)
)

export def makePair = fn (s: float): tuple of (T4, T4) -> (
    tuple((tensor of (float, 4)).full(s), (tensor of (float, 4)).full(s + 3.0f))
)
```

```babble
# babble preamble
def tlib = import("./tlib.ba")
def T4 = type tensor of (float, 4)

def Lin = class (def b: float) implements tlib.Scorer (
    def mk = fn (v: float): shared T4 -> (
        literally ((tensor of (float, 4)).full(v) + this.b)
    )
    def score = fn (x: T4): float -> (literally (x.sum().item() + this.b))
)

def St = class () () static (
    def mk = fn (c: bool, v: float): shared T4 -> (
        try (discard(1 // int(v))) catch: exception (
            # ok
        )
        if c then (((tensor of (float, 4)).full(v) + 1.0f) * 2.0f) else if v < 0.0f then (throw exception("e")) else ((tensor of (float, 4)).zeros() + v)
    )
)
```

```skip
babblebabble: has no tensor runtime
lean: unsupported: tensor
```

## Reassigned var accumulator inside loop preserves exact step sequence

```babble
def runLoop = fn (steps: int): float -> (
    var acc = (tensor of (float, 4)).of(1.0f, 2.0f, 3.0f, 4.0f)
    def delta = (tensor of (float, 4)).of(0.5f, 1.0f, 1.5f, 2.0f)
    for i in 0..<steps do (
        def tmp = acc + delta
        acc = tmp * 1.0f + float(i % 2)
    )
    acc.sum().item()
)
assert(int(runLoop(5) * 10.0f) == 430)
```

## Live transpose view prevents premature donation of backing tensor

```babble
def checkViewAlias = fn (k: float): float -> (
    def base = (tensor of (float, 2, 3)).of(1.0f, 2.0f, 3.0f, 4.0f, 5.0f, 6.0f) * k
    def tr = base.transpose(0, 1)
    def shifted = base + 10.0f
    tr.get(2, 0) + tr.get(1, 1) + shifted.get(0, 2)
)
assert(int(checkViewAlias(2.0f)) == 32)
```

## Destructured tuple elements with staggered lifetimes stay independent

```babble
def staggeredPair = fn (s: float): float -> (
    def (first, second) = tlib.makePair(s)
    def early = (first + 1.0f).sum().item()
    def next = (tensor of (float, 4)).full(early)
    (second + next).get(2)
)
assert(int(staggeredPair(2.0f)) == 17)
```

## Cross-module const borrowed read vs view-returning helper preserves storage

```babble
def crossMod = fn (v: float): float -> (
    def lv = (tensor of (float, 4)).of(1.0f, 2.0f, 3.0f, 4.0f) + v
    def s = tlib.sumBorrowed(lv) + (lv + 5.0f).get(3)
    def m = (tensor of (float, 2, 2)).of(1.0f, 2.0f, 3.0f, 4.0f) + v
    def vw = tlib.viewBorrowed(m)
    s + vw.get(1, 0) + (m * 10.0f).get(0, 1)
)
assert(int(crossMod(1.0f)) == 71)
```

## Sibling matmul projections with asymmetric lifetimes preserve both outputs

```babble
def sibMm = fn (s: float): float -> (
    def w1 = (tensor of (float, 2, 3)).of(1.0f, 0.0f, 1.0f, 0.0f, 1.0f, 1.0f)
    def w2 = (tensor of (float, 2, 3)).of(2.0f, 1.0f, 0.0f, 1.0f, 2.0f, 1.0f)
    def x = (tensor of (float, 3)).of(1.0f, 2.0f, 3.0f) * s
    def y1 = w1.matmul(x)
    def y2 = w2.matmul(x)
    (y1 + 10.0f).get(0) + y2.get(1)
)
assert(int(sibMm(2.0f)) == 34)
```

## Tensor live into catch and finally survives exception unwind intact

```babble
def unwind = fn (fail: bool): float -> (
    def v = (tensor of (float, 4)).of(2.0f, 4.0f, 6.0f, 8.0f)
    var fin = 0.0f
    def b = try (
        def t = v + 1.0f
        if fail then (throw exception("e"))
        t.get(0)
    ) catch: exception (
        v.get(2)
    ) finally (
        fin = v.get(3)
    )
    b + fin
)
assert(int(unwind(true)) == 14 and int(unwind(false)) == 11)
```

## Unique tensor parameter moved on one branch and read on the other

```babble
def brUniq = fn (u: unique tensor of (float, 4), mv: bool): float -> (
    if mv then ((move(u) + 3.0f).sum().item()) else ((u * 2.0f).sum().item())
)
def u1: unique tensor of (float, 4) = (tensor of (float, 4)).full(2.0f)
def u2: unique tensor of (float, 4) = (tensor of (float, 4)).full(2.0f)
assert(int(brUniq(move(u1), true)) == 20 and int(brUniq(move(u2), false)) == 16)
```

## Opaque non-zero-start dynamic slice preserves producer def across e-graph CSE

```babble
def dynSliceCse = fn (endIdx: int): float -> (
    def q = (tensor of (float, 2, 2, 4)).full(0.5f)
    def kc = tensor.arange(48).reshape of (6, 2, 4) ().cast of float () * 0.1f
    def kV = kc.slice(0, 2, endIdx).transpose(0, 1)
    def s1 = q.matmul(kV.transpose(1, 2)) * 0.5f
    def s2 = q.matmul(kV.transpose(1, 2)) * 0.5f
    s1.get(1, 1, 2) - s2.get(1, 1, 2)
)
assert(dynSliceCse(5) == 0.0f)
```

## Same-module fresh tuple helper with branch and literally preserves staggered reads

```babble
def mkPair = fn (flip: bool, v: float) -> (
    def a = (tensor of (float, 4)).full(v)
    def b = (tensor of (float, 4)).full(v + 2.0f)
    if flip then (tuple(a, b)) else (literally (tuple(b, a)))
)
def usePair = fn (f: bool): float -> (
    def (x, y) = mkPair(f, 3.0f)
    (x + 1.0f).get(0) + (y * 2.0f).get(1)
)
assert(int(usePair(true)) == 14 and int(usePair(false)) == 12)
```

## Match arms and mutable class field write after last tensor read preserve value

```babble
def Holder = class (var out: float = 0.0f)
def matchAndField = fn (tag: int): float -> (
    def h = Holder()
    def t = (tensor of (float, 4)).of(2.0f, 4.0f, 6.0f, 8.0f)
    def picked = match tag
        case 0 then (t.get(1))
        else (t.get(3))
    h.out = picked + 1.0f
    h.out
)
assert(int(matchAndField(0)) == 5 and int(matchAndField(2)) == 9)
```

## Polymorphic interface and class method tensor calls preserve live inputs

```babble
def evalIfc = fn (sc: tlib.Scorer, lin: Lin, v: float): float -> (
    def a = lin.mk(v)
    sc.score(a) + (a + 1.0f).get(0)
)
def lin = Lin(1.0f)
assert(int(evalIfc(lin, lin, 2.0f)) == 17 and int(evalIfc(tlib.ZeroScorer(), lin, 2.0f)) == 4)
```

## Early explicit return in fresh producer preserves allocated tensor

```babble
def earlyFresh = fn (c: bool, v: float): shared tensor of (float, 4) -> (
    def b = (tensor of (float, 4)).full(v)
    if c then (return (b + 1.0f) * 2.0f)
    literally (tuple(b + 3.0f, 1)).get(0)
)
def runEf = fn (c: bool): float -> (
    def t = earlyFresh(c, 2.0f)
    t.get(1) + (t + 4.0f).get(2)
)
assert(int(runEf(true)) == 16 and int(runEf(false)) == 14)
```

## Branched view-or-fused fresh producer preserves allocated tensor

```babble
def brView = fn (m: int, v: float): shared tensor of (float, 2, 2) -> (
    def b = (tensor of (float, 2, 2)).full(v)
    if m > 0 then ((b + 2.0f) * 1.0f) else (b.transpose(0, 1))
)
def runBv = fn (m: int): float -> (
    def t = brView(m, 2.0f)
    t.get(0, 1) + (t + 4.0f).get(1, 0)
)
assert(int(runBv(1)) == 12 and int(runBv(0)) == 8)
```

## Early explicit return aliasing borrowed parameter blocks premature donation

```babble
def earlyAlias = fn (c: bool, x: shared tensor of (float, 4)): shared tensor of (float, 4) -> (
    if c then (return x)
    (tensor of (float, 4)).zeros()
)
def checkEarlyAlias = fn (v: float): float -> (
    def t = (tensor of (float, 4)).full(v)
    def a = earlyAlias(true, t)
    a.get(1) + (t + 4.0f).get(2)
)
assert(int(checkEarlyAlias(5.0f)) == 14)
```

## Transparent nullable tuple return body proof allows read-only shared parameter

```babble
def rdOpt = fn (c: bool, x: shared tensor of (float, 4)): float? -> (
    if not c then (return null)
    literally (((x + 1.0f) * 2.0f).get(0))
)
def runTr = fn (v: float): float -> (
    def tx = (tensor of (float, 4)).full(v)
    (rdOpt(true, tx) otherwise 0.0f) + (tx + 1.0f).get(1)
)
assert(int(runTr(3.0f)) == 12)
```

## Escaping shared tensor parameter in opaque record return blocks premature donation

```babble
def Wrap = record (t: shared tensor of (float, 4))
def wrapOpaque = fn (c: bool, y: shared tensor of (float, 4)): Wrap -> (
    if c then (return Wrap(y))
    Wrap((tensor of (float, 4)).zeros())
)
def checkEsc = fn (v: float): float -> (
    def ty = (tensor of (float, 4)).full(v)
    def w = wrapOpaque(true, ty)
    w.t.get(0) + (ty + 2.0f).get(1)
)
assert(int(checkEsc(4.0f)) == 10)
```

## While loop and iterable for loop preserve outer tensor lifetimes

```babble
def runLoops = fn (n: int): float -> (
    def t1 = (tensor of (float, 4)).of(1.0f, 2.0f, 3.0f, 4.0f)
    var i = 0
    var acc = 0.0f
    while i < n do (
        acc += t1.get(i % 4)
        i += 1
    )
    def t2 = (tensor of (float, 4)).full(2.0f)
    for k in list(0, 2) do (acc += (t2 + 1.0f).get(k))
    acc
)
assert(int(runLoops(3)) == 12)
```

## Parallel blocks with and without join preserve outer tensor lifetimes

```babble
def runPar = fn (v: float): float -> (
    def t = (tensor of (float, 4)).full(v)
    parallel (discard(t.get(2)); discard(t.get(3)))
    var p = 0.0f
    parallel (def a = t.get(0); def b = t.get(1)) then (p = a + b)
    p + (t + 1.0f).get(0)
)
assert(int(runPar(5.0f)) == 16)
```

## Nullable tensor equality and inequality checks preserve storage

```babble
def nullCmp = fn (p: bool, v: float): float -> (
    def o1: tensor? of (float, 4) = if p then ((tensor of (float, 4)).full(v)) else (null)
    def o2: tensor? of (float, 4) = if p then (null) else ((tensor of (float, 4)).full(v))
    if o1 != null and null == o2 then (1.0f) else (0.0f)
)
assert(int(nullCmp(true, 3.0f)) == 1 and int(nullCmp(false, 3.0f)) == 0)
```

## Conditional owned tensor assignment preserves chosen branch storage

```babble
def condOwn = fn (p: bool, v: float): float -> (
    def ch = if p then ((tensor of (float, 4)).full(v) + 1.0f) else ((tensor of (float, 4)).zeros())
    (ch + 2.0f).get(0) + ch.get(2)
)
assert(int(condOwn(true, 3.0f)) == 10 and int(condOwn(false, 3.0f)) == 2)
```

## Dynamic as-cast tensor binding preserves backing storage

```babble
def castKeep = fn (v: float): float -> (
    def raw: any = (tensor of (float, 4)).full(v)
    def c = raw as tensor of (float, 4)
    (c + 2.0f).get(0) + c.get(3)
)
assert(int(castKeep(3.0f)) == 8)
```

## Repeated tuple index and duplicate tuple element alias prevent premature donation

```babble
def dupTuple = fn (v: float): float -> (
    def t = (tensor of (float, 4)).full(v)
    def dup = tuple(t, t.reshape of (2, 2) ())
    def p = literally (tuple((tensor of (float, 4)).full(v + 1.0f), (tensor of (float, 4)).zeros()))
    def a = p.get(0)
    def b = p.get(0)
    dup.get(0).get(0) + dup.get(1).get(1, 1) + (a + 2.0f).get(0) + b.get(3)
)
assert(int(dupTuple(3.0f)) == 16)
```

## Shared-typed fresh tuple helper with branched fused producer preserves staggered elements

```babble
def mkShTup = fn (c: bool, v: float): shared tuple of (shared T4, int) -> (
    def a = if c then (((tensor of (float, 4)).full(v) + 1.0f) * 2.0f) else ((tensor of (float, 4)).full(v) + 3.0f)
    tuple(a, 1)
)
def runShTup = fn (c: bool): float -> (
    def (x, tag) = mkShTup(c, 2.0f)
    (x + float(tag)).get(0) + x.get(2)
)
assert(int(runShTup(true)) == 13 and int(runShTup(false)) == 11)
```

## Fresh-or-throw helper and live direct variable alias preserve backing tensor

```babble
def mkOrThrow = fn (ok: bool, v: float): shared tensor of (float, 4) -> (
    if ok then (((tensor of (float, 4)).full(v) + 1.0f) * 2.0f) else (throw exception("bad"))
)
def runLiveAlias = fn (v: float): float -> (
    def orig = mkOrThrow(true, v)
    def alias = literally (orig)
    (alias + 1.0f).get(0) + (orig + 2.0f).get(3)
)
assert(int(runLiveAlias(2.0f)) == 15)
```

## Dynamic withDims callback read preserves outer local tensor

```babble
def runWithDims = fn (n: int): float -> (
    def dynT = (tensor of (float, dyn)).fromArray(array of float (n, init: 2.0f), n)
    def s = dynT.withDims(fn of (N: dim) (x: tensor of (float, N)): float -> (x.sum().item()))
    s + dynT.get(0)
)
assert(int(runWithDims(4)) == 10)
```

## Non-inlined static fresh-or-throw producer preserves allocated tensor

```babble
def viaSt = fn (v: float): shared T4 -> (
    try (discard(1 // int(v))) catch: exception (
        # keep frame
    )
    St.mk(true, v).slice(0, 0, 4)
)
def runSt = fn (v: float): float -> (
    def t = viaSt(v)
    def d = St.mk(true, v)
    (t + 1.0f).get(0) + t.get(3) + d.get(1)
)
assert(int(runSt(2.0f)) == 19)
```

## Non-inlined delegating method producer preserves element storage

```babble
def Del = class (def d: float) (
    def f = fn (v: float): shared T4 -> ((tensor of (float, 4)).full(v) + this.d)
    def wr = fn (v: float): shared T4 -> (
        try (discard(1 // int(v))) catch: exception (
            # ok
        )
        this.f(v)
    )
)
def goDel = fn (b: Del, v: float): float -> (
    def r = b.wr(v)
    (r + 2.0f).get(0) + r.get(2)
)
assert(int(goDel(Del(1.0f), 3.0f)) == 10)
```

## Non-inlined shared tuple producer preserves unpacked tensor storage

```babble
def mkShPair = fn (v: float): shared tuple of (shared T4, int) -> (
    try (discard(1 // int(v))) catch: exception (
        # ok
    )
    def a: shared T4 = (tensor of (float, 4)).full(v) + 1.0f
    tuple(a, 2)
)
def runShPair = fn (v: float): float -> (
    def r = mkShPair(v).get(0)
    (r + 2.0f).get(0) + r.get(2)
)
assert(int(runShPair(3.0f)) == 10)
```

## Transparent any-return body proof preserves shared tensor parameter

```babble
def pk = fn (m: int, x: shared T4, z: shared any): shared any -> (
    try (discard(1 // m)) catch: exception (
        # ok
    )
    if m == 1 then (literally ((tensor of (float, 4)).zeros() + 1.0f)) else if m == 2 then (tuple(1, 2)) else (z as T4)
)
def runPk = fn (v: float): float -> (
    def t = (tensor of (float, 4)).full(v)
    def _ = pk(1, t, 0)
    (t + 2.0f).get(1)
)
assert(int(runPk(3.0f)) == 5)
```

## Downcast and moved tuple element wrappers prevent premature donation

```babble
def checkWrap = fn (v: float): float -> (
    def t = (tensor of (float, 4)).full(v)
    def u: unique T4 = (tensor of (float, 4)).full(1.0f)
    def ta: shared any = t
    def p = tuple(ta as T4, ta as T4, move(u), 1)
    p.get(0).get(0) + p.get(1).get(2) + p.get(2).get(0) + (t + 2.0f).get(1)
)
assert(int(checkWrap(3.0f)) == 12)
```
