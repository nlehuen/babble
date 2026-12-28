# BIP079 Soundness Suite (BIP032 adversarial counterexamples)

Verifies soundness boundaries for path-dependent dimensions: mutable roots/fields, nullable paths,
non-dim fields, invariant container escapes, non-path dependent arguments, distinct instances,
and nothrow enforcement on dynamic `where` constructors.

```skip
lean: unsupported: tensor
```

## Mutable var root rejected in tensor shape (E0244)

```babble
var n: dim = 4
def x: shared tensor of (float, n) = (tensor of (float, 4)).ones()
```

```diagnostic
error[E0244]: Path-dependent dimension requires immutable def binding, got var: n
  --> <input>:2:33
   |
 2 | def x: shared tensor of (float, n) = (tensor of (float, 4)).ones()
   |                                 ^
```

## Mutable var field rejected in tensor shape (E0244)

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def MutCfg = class (var D: dim)
def c = MutCfg(4)
def x: shared tensor of (float, c.D) = (tensor of (float, 4)).ones()
```

```diagnostic
error[E0244]: Path-dependent dimension cannot traverse mutable var field: D
  --> <input>:3:33
   |
 3 | def x: shared tensor of (float, c.D) = (tensor of (float, 4)).ones()
   |                                 ^^^
```

## Nullable receiver rejected in dimension path (E0244)

```babble
def Cfg = record (D: dim)
def f = fn (c: Cfg?): int -> (
    def x: shared tensor of (float, c.D) = (tensor of (float, 4)).ones()
    x.dim(0)
)
```

```diagnostic
error[E0244]: Path-dependent dimension cannot traverse nullable receiver: c
  --> <input>:3:37
   |
 3 |     def x: shared tensor of (float, c.D) = (tensor of (float, 4)).ones()
   |                                     ^^^
```

## Non-dim int field rejected in dimension path (E0244)

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def BadCfg = record (D: int)
def c = BadCfg(4)
def x: shared tensor of (float, c.D) = (tensor of (float, 4)).ones()
```

```diagnostic
error[E0244]: Dimension path 'c.D' must have dim (int(>= 0)) type, got int
  --> <input>:3:33
   |
 3 | def x: shared tensor of (float, c.D) = (tensor of (float, 4)).ones()
   |                                 ^^^
```

## Non-path argument rejected when later parameter depends on it (E0245)

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def Cfg = record (D: dim)
def makeCfg = fn (): Cfg -> (Cfg(4))
def run = fn (c: Cfg, x: shared tensor of (float, c.D)): int -> (x.dim(0))
run(makeCfg(), (tensor of (float, 4)).ones())
```

```diagnostic
error[E0245]: Dependent argument 'c' must be an immutable def path because parameter 'x' depends on it
  --> <input>:4:1
   |
 4 | run(makeCfg(), (tensor of (float, 4)).ones())
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0240]: Dimension mismatch: expected c.D, got 4
  --> <input>:4:16
   |
 4 | run(makeCfg(), (tensor of (float, 4)).ones())
   |                ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Local dim cannot escape inside invariant mut list (E0245)

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def bad = fn (ys: array of int): mut list of (shared tensor of (float, dyn)) -> (
    def xs = (
        def n: dim = ys.size()
        def box = list of (shared tensor of (float, n)) ()
        box.add((tensor of (float, n)).ones())
        box
    )
    xs
)
```

```diagnostic
error[E0245]: Local dimension cannot escape inside invariant type: tensor of (float, n)
  --> <input>:2:14
   |
 2 | |     def xs = (
 3 | |         def n: dim = ys.size()
 4 | |         def box = list of (shared tensor of (float, n)) ()
 5 | |         box.add((tensor of (float, n)).ones())
 6 | |         box
 7 | |     )
   | |^

error[E0201]: Type error: expected list(tensor of (float, dyn)), got list(tensor of (float, n))
  --> <input>:8:5
   |
 8 |     xs
   |     ^^
```

## Distinct instances of the same record do not unify paths

```babble
def Cfg = record (D: dim)
def mix = fn (a: Cfg, b: Cfg, x: shared tensor of (float, a.D)): shared tensor of (float, b.D) -> (
    x
)
```

```diagnostic
error[E0240]: Dimension mismatch: expected b.D, got a.D
  --> <input>:3:5
   |
 3 |     x
   |     ^
```

## Dynamic where constructor cannot be called inside nothrow function (E0307)

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def Cfg = record (H: dim, Hkv: dim, G: dim) where H == Hkv * G
def bad = fn nothrow (h: dim, hkv: dim, g: dim): Cfg -> (Cfg(h, hkv, g))
```

```diagnostic
error[E0307]: Function bad declared nothrow violates nothrow guarantee
  --> <input>:2:11
   |
 2 | def bad = fn nothrow (h: dim, hkv: dim, g: dim): Cfg -> (Cfg(h, hkv, g))
   |           ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Forward parameter reference in dependent function rejected (E0245)

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def Cfg = record (D: dim)
def bad = fn (x: shared tensor of (float, c.D), c: Cfg): int -> (x.dim(0))
```

```diagnostic
error[E0245]: Forward or cyclic dependent parameter reference: c
  --> <input>:2:43
   |
 2 | def bad = fn (x: shared tensor of (float, c.D), c: Cfg): int -> (x.dim(0))
   |                                           ^^^
```

## Dynamic tensor broadcast mismatch inside RMSNorm-like expression still throws at -O2

```babble
def run = fn (x: shared tensor of (float, dyn, 2), wrongRows: dim): shared tensor of (float, dyn, 2) -> (
    def sq = (x * x).mean(0, true)
    def inv = (sq + 1e-5f).rsqrt()
    x * inv.broadcast of (wrongRows, 2) ()
)
try (
    def _ = run((tensor of (float, 3, 2)).ones(), 5)
    print("PWNED!")
) catch _ (
    print("caught")
)
```

```stdout
caught
```

## Unknown field in dimension path rejected (E0244)

```babble
def Cfg = record (D: dim)
def c = Cfg(4)
def x: shared tensor of (float, c.nope) = (tensor of (float, 4)).ones()
```

```diagnostic
error[E0244]: No such dimension field 'nope' on Cfg
  --> <input>:3:33
   |
 3 | def x: shared tensor of (float, c.nope) = (tensor of (float, 4)).ones()
   |                                 ^^^^^^
```

## Method member rejected in dimension path (E0244)

```babble
def Cfg = record (D: dim) (def getD = fn (): dim -> (this.D))
def c = Cfg(4)
def x: shared tensor of (float, c.getD) = (tensor of (float, 4)).ones()
```

```diagnostic
error[E0244]: Path-dependent dimension cannot reference method: getD
  --> <input>:3:33
   |
 3 | def x: shared tensor of (float, c.getD) = (tensor of (float, 4)).ones()
   |                                 ^^^^^^
```

## Non-nominal receiver rejected in dimension path (E0244)

```babble
def n: int = 4
def x: shared tensor of (float, n.D) = (tensor of (float, 4)).ones()
```

```diagnostic
error[E0244]: Cannot select dimension field 'D' on non-record type int
  --> <input>:2:33
   |
 2 | def x: shared tensor of (float, n.D) = (tensor of (float, 4)).ones()
   |                                 ^^^
```

## Local dim cannot escape in contravariant function parameter (E0245)

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def bad = fn (ys: array of int): fn (shared tensor of (float, dyn)): int -> (
    def f = (
        def n: dim = ys.size()
        fn (x: shared tensor of (float, n)): int -> (x.dim(0))
    )
    f
)
```

```diagnostic
error[E0245]: Local dimension cannot escape inside invariant type: tensor of (float, n)
  --> <input>:2:13
   |
 2 | |     def f = (
 3 | |         def n: dim = ys.size()
 4 | |         fn (x: shared tensor of (float, n)): int -> (x.dim(0))
 5 | |     )
   | |^

error[E0312]: Type error: expected (p0: shared tensor of (float, dyn)): int, got (x: shared tensor of (float, n)): int
  --> <input>:6:5
   |
 6 |     f
   |     ^
```

## Local dim cannot escape inside mutable array or invariant record refinement (E0245)

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def Cfg = record (D: dim)
def bad = fn (ys: array of int): mut array of Cfg -> (
    def a = (
        def n: dim = ys.size()
        def arr = (array of (Cfg of (D = n)))(1, init: Cfg(n))
        arr
    )
    a
)
```

```diagnostic
error[E0245]: Local dimension cannot escape inside invariant type: Cfg of (D = n)
  --> <input>:3:13
   |
 3 | |     def a = (
 4 | |         def n: dim = ys.size()
 5 | |         def arr = (array of (Cfg of (D = n)))(1, init: Cfg(n))
 6 | |         arr
 7 | |     )
   | |^
```

## Invalid this, private field, and non-dim parameter/header/local paths rejected (E0244)

```babble
# babble large="covers this-outside-class, private field, and non-dim param/header/local path errors"
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def x1: shared tensor of (float, this.D) = (tensor of (float, 4)).ones()
def Secret = class (private def D: dim)
def s = Secret(4)
def x2: shared tensor of (float, s.D) = (tensor of (float, 4)).ones()
def f = fn (n: int, t: shared tensor of (float, n)): int -> (t.dim(0))
def BadRec = record (D: int, t: shared tensor of (float, D))
def m: int = 4
def x3: shared tensor of (float, m) = (tensor of (float, 4)).ones()
```

```diagnostic
error[E0244]: Cannot use 'this' in dimension outside a class or interface
  --> <input>:1:34
   |
 1 | def x1: shared tensor of (float, this.D) = (tensor of (float, 4)).ones()
   |                                  ^^^^^^

error[E0211]: D is private
  --> <input>:4:34
   |
 4 | def x2: shared tensor of (float, s.D) = (tensor of (float, 4)).ones()
   |                                  ^^^

error[E0244]: Dimension path 'n' must have dim (int(>= 0)) type, got int
  --> <input>:5:49
   |
 5 | def f = fn (n: int, t: shared tensor of (float, n)): int -> (t.dim(0))
   |                                                 ^

error[E0244]: Dimension path 'D' must have dim (int(>= 0)) type, got int
  --> <input>:6:58
   |
 6 | def BadRec = record (D: int, t: shared tensor of (float, D))
   |                                                          ^

error[E0244]: Dimension path 'm' must have dim (int(>= 0)) type, got int
  --> <input>:8:34
   |
 8 | def x3: shared tensor of (float, m) = (tensor of (float, 4)).ones()
   |                                  ^
```

## Bare this in dimension path rejected

```babble
def BareThis = record (D: dim, v: shared tensor of (float, this))
```

```diagnostic
error[E0010]: Syntax error: unexpected 'this'
  --> <input>:1:60
   |
 1 | def BareThis = record (D: dim, v: shared tensor of (float, this))
   |                                                            ^^^^ unexpected 'this'
```

## Invariant generic class escape rejected

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def Inv of T = class (var item: T)
def bad = fn (ys: array of int): Inv of (shared tensor of (float, dyn)) -> (
    def box = (
        def n: dim = ys.size()
        Inv((tensor of (float, n)).ones())
    )
    box
)
```

```diagnostic
error[E0245]: Local dimension cannot escape inside invariant type: tensor of (float, n)
  --> <input>:3:15
   |
 3 | |     def box = (
 4 | |         def n: dim = ys.size()
 5 | |         Inv((tensor of (float, n)).ones())
 6 | |     )
   | |^
```

## Inferred result dims follow each call's own argument

```babble
def Cfg = record (n: dim)
def Model = record (config: Cfg, w: shared tensor of (double, config.n))
def weights = fn (m: Model) -> (m.w + m.w)
def bad = fn (a: Model, b: Model) -> (weights(a) + weights(b))
```

```diagnostic
error[E0240]: Tensor shape mismatch: cannot broadcast (a.config.n) and (b.config.n) (use .broadcast of (...) () explicitly)
  --> <input>:4:39
   |
 4 | def bad = fn (a: Model, b: Model) -> (weights(a) + weights(b))
   |                                       ^^^^^^^^^^^^^^^^^^^^^^^
```

## Inferred body keeps dims of different parameters distinct

```babble
def Cfg = record (n: dim)
def Model = record (config: Cfg, w: shared tensor of (double, config.n))
def bad = fn (a: Model, y: shared tensor of (double, a.config.n), b: Model) -> (y + b.w)
```

```diagnostic
error[E0240]: Tensor shape mismatch: cannot broadcast (a.config.n) and (b.config.n) (use .broadcast of (...) () explicitly)
  --> <input>:3:81
   |
 3 | def bad = fn (a: Model, y: shared tensor of (double, a.config.n), b: Model) -> (y + b.w)
   |                                                                                 ^^^^^^^
```

## Closure returned by an inferred function does not leak its parameter's dim

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def Cfg = record (n: dim)
def Model = record (config: Cfg, w: shared tensor of (double, config.n))
def keep = fn (m: Model) -> (fn () -> (m.w))
def a = Model(Cfg(3), (tensor of (double, 3)).ones())
def b = Model(Cfg(4), (tensor of (double, 4)).ones())
def exact: shared tensor of (double, a.config.n) = keep(b)()
```

```diagnostic
error[E0240]: Dimension mismatch: expected a.config.n, got dyn — narrow with 'is' or 'as'
  --> <input>:6:52
   |
 6 | def exact: shared tensor of (double, a.config.n) = keep(b)()
   |                                                    ^^^^^^^^^
```

## Nested function rejects another parameter's dim

```babble
def Cfg = record (n: dim)
def Model = record (config: Cfg, w: shared tensor of (double, config.n))
def bad = fn (m: Model, o: Model): int -> (
    def size = fn (x: shared tensor of (double, m.config.n)): int -> (x.dim(0))
    size(o.w)
)
```

```diagnostic
error[E0240]: Dimension mismatch: expected m.config.n, got o.config.n
  --> <input>:5:10
   |
 5 |     size(o.w)
   |          ^^^
```

## Function type inside a signature cannot use that signature's parameter (E0245)

```babble
# skip babblebabble: self-hosted checker does not reject escaping dims
def Cfg = record (n: dim)
def bad = fn (c: Cfg, f: fn (x: shared tensor of (double, c.n)): int): int -> (1)
```

```diagnostic
error[E0245]: Forward or cyclic dependent parameter reference: c
  --> <input>:2:59
   |
 2 | def bad = fn (c: Cfg, f: fn (x: shared tensor of (double, c.n)): int): int -> (1)
   |                                                           ^^^
```

## Returned function cannot take a dim of the function that made it (E0245)

```babble
# skip babblebabble: self-hosted checker does not reject escaping dims
def Cfg = record (n: dim)
def bad = fn (c: Cfg) -> (fn (x: shared tensor of (double, c.n)): int -> (x.dim(0)))
```

```diagnostic
error[E0245]: Local dimension cannot escape inside invariant type: tensor of (double, c.n)
  --> <input>:2:11
   |
 2 | def bad = fn (c: Cfg) -> (fn (x: shared tensor of (double, c.n)): int -> (x.dim(0)))
   |           ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Returned function cannot leak a dim inside an invariant result (E0245)

```babble
# skip babblebabble: self-hosted checker does not reject escaping dims
def Cfg = record (n: dim)
def Model = record (config: Cfg, w: shared tensor of (double, config.n))
def bad = fn (m: Model) -> (fn () -> (array.of(m.w)))
```

```diagnostic
error[E0245]: Local dimension cannot escape inside invariant type: tensor of (double, m.config.n)
  --> <input>:3:11
   |
 3 | def bad = fn (m: Model) -> (fn () -> (array.of(m.w)))
   |           ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```
