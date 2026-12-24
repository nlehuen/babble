# BIP079: Dependent interfaces, named dim refinements, and runtime is/as narrowing

Covers dependent interfaces with `where` constraints, interface conformance checking, named
`of (D = ...)` refinements combined with type arguments and tensors, and runtime `is`/`as`
narrowing.

## Dependent interface with where constraint and conforming record

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
# skip lean: unsupported: tensor
def AttnCfg = interface where H == Hkv * G (def H: dim; def Hkv: dim; def G: dim; def K: dim)
def LlamaCfg = record (H: dim, Hkv: dim, G: dim, K: dim) implements AttnCfg where H == Hkv * G
def kvCount = fn (c: AttnCfg): int -> (
    (tensor of (float, c.H, c.K)).ones().reshape of (c.Hkv, c.G, c.K) ().dim(0)
)
print(kvCount(LlamaCfg(8, 2, 4, 16)))
```

```stdout
2
```

## Record failing to satisfy interface where constraint is rejected

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
# skip lean: unsupported: tensor
def AttnCfg = interface where H == Hkv * G (def H: dim; def Hkv: dim; def G: dim)
def BadCfg = record (H: dim, Hkv: dim, G: dim) implements AttnCfg
```

```diagnostic
error[E0243]: Dimension constraint failed: BadCfg does not satisfy AttnCfg constraint H == G * Hkv
  --> <input>:2:14
   |
 2 | def BadCfg = record (H: dim, Hkv: dim, G: dim) implements AttnCfg
   |              ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Combined type argument and named dim refinement with automatic constructor synthesis

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
# skip lean: unsupported: tensor
def Box of T = record (D: dim, item: T, vec: shared tensor of (float, D))
def b = Box(4, "hi", (tensor of (float, 4)).ones())
def exact: Box of (string, D = 4) = b
def wide: Box of string = exact
def take4 = fn (x: Box of (string, D = 4)): shared tensor of (float, 4) -> (x.vec)
print(wide.item + "," + take4(exact).dim(0))
```

```stdout
hi,4
```

## Runtime is narrowing refines record dim field for downstream tensor operations

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
# skip lean: unsupported: tensor
def Cfg = record (D: dim)
def use4 = fn (x: shared tensor of (float, 4)): int -> (x.dim(0))
def run = fn (c: Cfg): int -> (
    if c is Cfg of (D = 4) then (use4((tensor of (float, c.D)).ones())) else (0)
)
print("" + run(Cfg(4)) + "," + run(Cfg(8)))
```

```stdout
4,0
```

## Sub-interface inherits parent where constraint and named args construct dependent records

```babble
# babble large="tests interface inheritance of parent where constraints and named-arg record construction"
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
# skip lean: unsupported: tensor
def BaseCfg = interface where H == Hkv * G (def H: dim; def Hkv: dim; def G: dim)
def SubCfg = interface extends BaseCfg where D == H * K (def K: dim; def D: dim)
def FullCfg = record (H: dim, Hkv: dim, G: dim, K: dim, D: dim) implements SubCfg where (H == Hkv * G, D == H * K)
def c = FullCfg(G: 4, H: 8, Hkv: 2, K: 3, D: 24)
def use = fn (s: SubCfg): int -> (
    (tensor of (float, s.D)).ones().reshape of (s.Hkv, s.G, s.K) ().dim(1)
)
print(use(c))
```

```stdout
4
```

## Runtime as cast failure on mismatched named dim refinement

```babble
# skip lean: unsupported: tensor
def Cfg = record (D: dim)
def c: Cfg = Cfg(8)
def anyVal: any = "not-a-cfg"
def ok = anyVal is Cfg of (D = 8)
try (
    def _ = c as Cfg of (D = 4)
    print("unexpected")
) catch _ (
    print("" + ok + ",caught")
)
```

```stdout
false,caught
```

## Duplicate dim refinement field rejected

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
# skip lean: unsupported: tensor
def Cfg = record (D: dim)
def f = fn (c: Cfg of (D = 4, D = 4)): int -> (c.D)
```

```diagnostic
error[E0102]: Duplicate dim refinement for field: D
  --> <input>:2:31
   |
 2 | def f = fn (c: Cfg of (D = 4, D = 4)): int -> (c.D)
   |                               ^^^^^
```

## Unknown dim refinement field rejected

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
# skip lean: unsupported: tensor
def Cfg = record (D: dim)
def f = fn (c: Cfg of (NoSuch = 4)): int -> (c.D)
```

```diagnostic
error[E0244]: No such field for dim refinement on Cfg: NoSuch
  --> <input>:2:24
   |
 2 | def f = fn (c: Cfg of (NoSuch = 4)): int -> (c.D)
   |                        ^^^^^^^^^^
```

## Mutable var field rejected in named dim refinement

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
# skip lean: unsupported: tensor
def MutCfg = class (var D: dim)
def f = fn (c: MutCfg of (D = 4)): int -> (c.D)
```

```diagnostic
error[E0244]: Dim refinement requires an immutable def field of type dim: D
  --> <input>:2:27
   |
 2 | def f = fn (c: MutCfg of (D = 4)): int -> (c.D)
   |                           ^^^^^
```

## Non-dim field rejected in named dim refinement

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
# skip lean: unsupported: tensor
def BadCfg = record (D: int)
def f = fn (c: BadCfg of (D = 4)): int -> (c.D)
```

```diagnostic
error[E0244]: Dim refinement field 'D' must have dim (int(>= 0)) type, got int
  --> <input>:2:27
   |
 2 | def f = fn (c: BadCfg of (D = 4)): int -> (c.D)
   |                           ^^^^^
```

## Positional type argument after named dim refinement rejected

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
# skip lean: unsupported: tensor
def Box of T = record (D: dim, item: T)
def f = fn (b: Box of (D = 4, string)): int -> (b.D)
```

```diagnostic
error[E0244]: Positional type arguments must come before named dim refinements
  --> <input>:2:31
   |
 2 | def f = fn (b: Box of (D = 4, string)): int -> (b.D)
   |                               ^^^^^^
```

## Wrong positional type argument count with named dim refinement rejected

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
# skip lean: unsupported: tensor
def Box of T = record (D: dim, item: T)
def f = fn (b: Box of (string, int, D = 4)): int -> (b.D)
```

```diagnostic
error[E0204]: Wrong number of type arguments: expected 1, got 2
  --> <input>:2:16
   |
 2 | def f = fn (b: Box of (string, int, D = 4)): int -> (b.D)
   |                ^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Named dim refinement mismatch rejected in subtyping

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
# skip lean: unsupported: tensor
def Cfg = record (D: dim)
def a: Cfg of (D = 4) = Cfg(4)
def b: Cfg of (D = 8) = a
```

```diagnostic
error[E0201]: Type error: expected Cfg of (D = 8), got Cfg of (D = 4)
  --> <input>:3:25
   |
 3 | def b: Cfg of (D = 8) = a
   |        -------------- expected type declared here
   |                         ^
```

## Joining refined instances keeps shared refinements and drops differing ones

```babble
# babble large="exercises DimRefinementAlgebra.joinInstanceRefinements across equal, differing, and disjoint branches"
def Cfg = record (D: dim, H: dim)
def pick = fn (flag: bool): int -> (
    def c1 = Cfg(4, 2)
    def c2 = Cfg(4, 2)
    def jSame = if flag then (c1) else (c2)
    def jShared = if flag then (Cfg(4, 2)) else (Cfg(4, 8))
    def jWide = if flag then (Cfg(4, 2)) else (Cfg(6, 8))
    def ok1: Cfg of (D = 4, H = 2) = jSame
    def ok2: Cfg of (D = 4) = jShared
    def ok3: Cfg = jWide
    ok1.D + ok2.D + ok3.H
)
print("" + pick(true) + "," + pick(false))
```

```stdout
10,16
```

## Generic dim parameter substituted inside named dim refinement and covariant block escape

```babble
# babble large="exercises TypeWalk.mapDimRefinements, PathDimTransforms.widenRec, and closure capture of local dim"
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
# skip lean: unsupported: tensor
def Cfg2 = record (A: dim, B: dim)
def Box of T = record (D: dim, item: T)
def readBox of (M: dim) = fn (b: Box of (string, D = M)): int -> (b.D)
def escapeBoxes = fn (xs: array of int): int -> (
    def escaped = (
        def n: dim = xs.size()
        tuple(Box(n, (tensor of (float, n)).ones()), Cfg2(4, n))
    )
    def mk = (
        def n: dim = xs.size()
        fn (): shared tensor of (float, n) -> ((tensor of (float, n)).ones())
    )
    def (b0, c0) = escaped
    def keepA: Cfg2 of (A = 4) = c0
    b0.item.dim(0) + keepA.A + mk().dim(0)
)
print("" + readBox(Box(7, "hi")) + "," + escapeBoxes(array.of(1, 2, 3)))
```

```stdout
7,10
```

## Record implementing refined interface satisfies parent where constraint

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
# skip lean: unsupported: tensor
def BaseCfg = interface where H == 8 (def H: dim)
def Fixed8 = record (H: dim) implements BaseCfg of (H = 8)
def run = fn (c: BaseCfg, x: shared tensor of (float, c.H)): int -> (x.dim(0))
def f = Fixed8(8)
print(run(x: (tensor of (float, f.H)).ones(), c: f))
```

```stdout
8
```

## Closure capturing record for runtime dim refinement is check

```babble
# skip lean: unsupported: tensor
def Cfg = record (D: dim)
def makeCheck = fn (d: dim): fn (any): bool -> (
    def c = Cfg(d)
    fn (x: any): bool -> (x is Cfg of (D = c.D))
)
def chk = makeCheck(4)
print("" + chk(Cfg(4)) + "," + chk(Cfg(9)))
```

```stdout
true,false
```

## Type parameter upper bound violation with named dim refinement rejected

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
# skip lean: unsupported: tensor
def Plain = record (v: int)
def OrdBox of (T: java.lang.Comparable of T) = record (D: dim, item: T)
def bad = fn (x: OrdBox of (Plain, D = 4)): int -> (x.D)
```

```diagnostic
error[E0205]: Type error: type argument Plain does not satisfy bound java.lang.Comparable(Plain)
  --> <input>:3:29
   |
 3 | def bad = fn (x: OrdBox of (Plain, D = 4)): int -> (x.D)
   |                             ^^^^^
```

## Dependent function returning generic record with type arg and path refinement

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
# skip lean: unsupported: tensor
def Cfg = record (D: dim)
def Box of T = record (D: dim, item: T, v: shared tensor of (float, D))
def wrap = fn (c: Cfg, s: string): Box of (string, D = c.D) -> (
    Box(c.D, s, (tensor of (float, c.D)).ones())
)
def c = Cfg(5)
def b = wrap(c, "ok")
def ok: Box of (string, D = c.D) = b
print(ok.item + "," + ok.v.dim(0))
```

```stdout
ok,5
```

## Generic record is check with pure dim refinement and invariant list refinement equality

```babble
# skip lean: unsupported: tensor
def Cfg = record (D: dim)
def Box of T = record (D: dim, item: T)
def b: any = Box(4, "hi")
def l1: mut list of (Cfg of (D = 4)) = list of (Cfg of (D = 4)) (Cfg(4))
def l2: mut list of (Cfg of (D = 4)) = l1
print("" + (b is Box of (D = 4)) + "," + (b is Box of (D = 9)) + "," + l2.size())
```

```stdout
true,false,1
```

## Generic record is check with erased type arg plus dim refinement rejected

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
# skip lean: unsupported: tensor
def Box of T = record (D: dim, item: T)
def check = fn (x: any): bool -> (x is Box of (string, D = 4))
```

```diagnostic
error[E0230]: Cannot test erased type arguments with 'is': use 'is Box'
  --> <input>:2:40
   |
 2 | def check = fn (x: any): bool -> (x is Box of (string, D = 4))
   |                                        ^^^^^^^^^^^^^^^^^^^^^^
```

## Invariant mut list rejects differing dim refinements

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
# skip lean: unsupported: tensor
def Cfg = record (D: dim)
def a: mut list of (Cfg of (D = 4)) = list of (Cfg of (D = 4)) ()
def b: mut list of (Cfg of (D = 8)) = a
```

```diagnostic
error[E0201]: Type error: expected list(Cfg of (D = 8)), got list(Cfg of (D = 4))
  --> <input>:3:39
   |
 3 | def b: mut list of (Cfg of (D = 8)) = a
   |        ---------------------------- expected type declared here
   |                                       ^
```

## Unknown dim or type in named dim refinement rejected

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
# skip lean: unsupported: tensor
def Box of T = record (D: dim, item: T)
def bad1 = fn (x: Box of (string, D = NoSuch)): int -> (x.D)
def bad2 = fn (x: Box of (NoSuchType, D = 4)): int -> (x.D)
```

```diagnostic
error[E0243]: Unknown dimension parameter: NoSuch
  --> <input>:2:39
   |
 2 | def bad1 = fn (x: Box of (string, D = NoSuch)): int -> (x.D)
   |                                       ^^^^^^

error[E0203]: Unknown type: NoSuchType
  --> <input>:3:27
   |
 3 | def bad2 = fn (x: Box of (NoSuchType, D = 4)): int -> (x.D)
   |                           ^^^^^^^^^^
```

## Generic dim inference mismatch on refined records rejected

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
# skip lean: unsupported: tensor
def Cfg = record (D: dim)
def same of (N: dim) = fn (a: Cfg of (D = N), b: Cfg of (D = N)): int -> (a.D)
same(Cfg(4), Cfg(5))
```

```diagnostic
error[E0201]: Type error: expected Cfg of (D = 4), got Cfg of (D = 5)
  --> <input>:3:14
   |
 3 | same(Cfg(4), Cfg(5))
   |              ^^^^^^
```

## Joining unrefined records and differing type arguments with refinements

```babble
# skip lean: unsupported: tensor
def Cfg = record (D: dim)
def Box of T = record (D: dim, item: T)
def run = fn (flag: bool, a: Cfg, b: Cfg): int -> (
    def u = if flag then (a) else (b)
    def j: any = if flag then (Box of (int) (4, 1)) else (Box of (string) (4, "s"))
    u.D + (if j is Box of (D = 4) then (1) else (0))
)
print("" + run(true, Cfg(3), Cfg(5)) + "," + run(false, Cfg(3), Cfg(5)))
```

```stdout
4,6
```

## Covariant block escape widens local dims across unions, tuples, functions, and Java containers

```babble
# babble large="exercises PathDimTransforms.widenRec across union, tuple, function, JavaInstance, and mixed static+local shapes"
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
# skip lean: unsupported: tensor
def Box of T = record (item: T)
def run = fn (xs: array of int, flag: bool): int -> (
    def u = (
        def n: dim = xs.size()
        def r: shared tensor of (float, 2, n) | int = if flag then ((tensor of (float, 2, n)).ones()) else (7)
        r
    )
    def t = (
        def n: dim = xs.size()
        tuple((tensor of (float, 2, n)).ones(), 9)
    )
    def f = (
        def n: dim = xs.size()
        fn (k: int): shared tensor of (float, n) -> ((tensor of (float, n)).ones())
    )
    def b = (
        def n: dim = xs.size()
        Box((tensor of (float, n)).ones())
    )
    def uVal = if u is int then (u) else (u.dim(1))
    def (t0, t1) = t
    uVal + t0.dim(1) + t1 + f(0).dim(0) + b.item.dim(0)
)
print("" + run(array.of(1, 2, 3), true) + "," + run(array.of(1, 2, 3), false))
```

```stdout
21,25
```

## Escaping local dim inside mutable Java container is rejected

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
# skip lean: unsupported: tensor
def bad = fn (xs: array of int): int -> (
    def jl = (
        def n: dim = xs.size()
        def l = java.util.ArrayList of (shared tensor of (float, n)) ()
        l.add((tensor of (float, n)).ones())
        l
    )
    jl.size()
)
```

```diagnostic
error[E0245]: Local dimension cannot escape inside invariant type: tensor of (float, n)
  --> <input>:2:14
   |
 2 | |     def jl = (
 3 | |         def n: dim = xs.size()
 4 | |         def l = java.util.ArrayList of (shared tensor of (float, n)) ()
 5 | |         l.add((tensor of (float, n)).ones())
 6 | |         l
 7 | |     )
   | |^
```

## Generic array element error with named dim refinement rejected

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
# skip lean: unsupported: tensor
def ArrBox of T = record (D: dim, arr: array of T)
def bad = fn (x: ArrBox of (int, D = 4)): int -> (x.D)
```

```diagnostic
error[E0220]: Type error: type argument int cannot be a primitive in array of T
  --> <input>:2:18
   |
 2 | def bad = fn (x: ArrBox of (int, D = 4)): int -> (x.D)
   |                  ^^^^^^^^^^^^^^^^^^^^^^
```

## Safe navigation, negative literal, and dynamic tensor dim do not form static dims

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
# skip lean: unsupported: tensor
def Cfg = record (D: dim)
def Wrap = record (x: int)
def run = fn (flag: bool, t: shared tensor of (float, dyn)): int -> (
    def mc: Cfg? = if flag then (Cfg(4)) else (null)
    def dOpt = mc?.D
    (if dOpt != null then (dOpt) else (0)) + Wrap(-1).x + Wrap(t.dim(0)).x
)
def t3: shared tensor of (float, dyn) = (tensor of (float, 3)).ones()
print("" + run(true, t3) + "," + run(false, t3))
```

```stdout
6,2
```

## Unknown named argument in dependent function and dependent constructor calls rejected

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
# skip lean: unsupported: tensor
def Cfg = record (D: dim) where D == D
def f = fn (c: Cfg, x: shared tensor of (float, c.D)): int -> (x.dim(0))
def bad1 = Cfg(bogus: 4)
def bad2 = f(bogus: 4)
```

```diagnostic
error[E0220]: No such parameter: bogus
  --> <input>:3:12
   |
 3 | def bad1 = Cfg(bogus: 4)
   |            ^^^^^^^^^^^^^

error[E0220]: No such parameter: bogus
  --> <input>:4:12
   |
 4 | def bad2 = f(bogus: 4)
   |            ^^^^^^^^^^^

error[E0245]: Dependent argument 'c' must be an immutable def path because parameter 'x' depends on it
  --> <input>:4:12
   |
 4 | def bad2 = f(bogus: 4)
   |            ^^^^^^^^^^^
```

## Dynamic tensor dim passed to record where constraint is checked at runtime

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
# skip lean: unsupported: tensor
def Pair = record (A: dim, B: dim) where A == B
def make = fn (x: shared tensor of (float, dyn), y: shared tensor of (float, dyn)): string -> (
    try ("ok:" + string(Pair(x.dim(0), y.dim(0)).A)) catch _: exception ("fail")
)
print(make((tensor of (float, 3)).ones(), (tensor of (float, 3)).ones()) + "," + make((tensor of (float, 3)).ones(), (tensor of (float, 4)).ones()))
```

```stdout
ok:3,fail
```

## Nested this.cfg.D path inside class method

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
# skip lean: unsupported: tensor
def Cfg = record (D: dim)
def Layer = class (c: Cfg) (
    def cfg: Cfg = c
    def makeW = fn (): shared tensor of (float, this.cfg.D) -> ((tensor of (float, this.cfg.D)).ones())
)
def l = Layer(Cfg(6))
print(l.makeW().dim(0))
```

```stdout
6
```
