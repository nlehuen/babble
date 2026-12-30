# `std/autograd` static type and purity diagnostics (`E0246`, `E0247`, `BIP107`)

Covers parameter-tree validation (`E0246`), scalar-loss checks (`E0246`), tangent/residual
type mismatches (`E0246`), and purity/determinism checks (`E0247`).

```skip
lean: unsupported: tensor
```

```babble
# babble preamble
def ag = import("std/autograd")
```

## E0246: non-scalar tensor loss rejected in grad

```babble
def x = (tensor of (float, 3)).ones()
def g = ag.grad(fn (v: tensor of (float, 3)): tensor of (float, 3) -> (v * 2.0f), x)
```

```diagnostic
error[E0246]: Autograd type error: objective function must return a floating-point scalar or 0-D floating tensor, got tensor of (float, 3)
  --> <input>:3:17
   |
 3 | def g = ag.grad(fn (v: tensor of (float, 3)): tensor of (float, 3) -> (v * 2.0f), x)
   |                 ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## E0246: parameter tree with zero floating leaves rejected

```babble
def Meta = record (n: int, flag: bool)
def g = ag.grad(fn (m: Meta): double -> (1.0), Meta(3, true))
```

```diagnostic
error[E0246]: Autograd type error: parameter type Meta has no differentiable floating-point leaves
  --> <input>:3:48
   |
 3 | def g = ag.grad(fn (m: Meta): double -> (1.0), Meta(3, true))
   |                                                ^^^^^^^^^^^^^
```

## E0246: mutable class rejected in parameter tree

```babble
def Counter = class (var x: double)
def g = ag.grad(fn (c: Counter): double -> (c.x), Counter(1.0))
```

```diagnostic
error[E0246]: Autograd type error: unsupported nominal type in parameter tree (expected record or enum, got Counter)
  --> <input>:3:51
   |
 3 | def g = ag.grad(fn (c: Counter): double -> (c.x), Counter(1.0))
   |                                                   ^^^^^^^^^^^^
```

## E0246: JVP tangent shape mismatch

```babble
def x = (tensor of (float, 3)).ones()
def v = (tensor of (float, 4)).ones()
def p = ag.jvp(fn (t: tensor of (float, 3)): tensor of (float, 3) -> (t * 2.0f), x, v)
```

```diagnostic
error[E0246]: Autograd type error: tangent type tensor of (float, 4) does not match primal type tensor of (float, 3)
  --> <input>:4:85
   |
 4 | def p = ag.jvp(fn (t: tensor of (float, 3)): tensor of (float, 3) -> (t * 2.0f), x, v)
   |                                                                                     ^
```

## E0247: io callback rejected in grad

```babble
def g = ag.grad(fn io (x: double): double -> (println(x); x * x), 3.0)
```

```diagnostic
error[E0247]: Autograd differentiability error: expected pure function, got fn io (x: double): double
  --> <input>:2:17
   |
 2 | def g = ag.grad(fn io (x: double): double -> (println(x); x * x), 3.0)
   |                 ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## E0247: unseeded non-deterministic rand inside differentiated function rejected

```babble
# skip babblebabble: reports a different diagnostic
def x = (tensor of (float, 2)).ones()
def g = ag.grad(fn (t: tensor of (float, 2)): float -> ((t + (tensor of (float, 2)).rand()).sum().item()), x)
```

```diagnostic
error[E0247]: Autograd differentiability error: expected pure function, got fn (t: tensor of (float, 2)): float
  --> <input>:3:17
   |
 3 | def g = ag.grad(fn (t: tensor of (float, 2)): float -> ((t + (tensor of (float, 2)).rand()).sum().item()), x)
   |                 ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0302]: Function violates deterministic guarantee: mark function as volatile (or io)
  --> <input>:3:17
   |
 3 | def g = ag.grad(fn (t: tensor of (float, 2)): float -> ((t + (tensor of (float, 2)).rand()).sum().item()), x)
   |                 ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## E0247: outer var mutation inside differentiated function rejected

```babble
var steps = 0
def g = ag.grad(fn (x: double): double -> (steps += 1; x * x), 2.0)
```

```diagnostic
error[E0247]: Autograd differentiability error: expected pure function, got fn (x: double): double
  --> <input>:3:17
   |
 3 | def g = ag.grad(fn (x: double): double -> (steps += 1; x * x), 2.0)
   |                 ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0301]: Function violates pure guarantee (performs I/O or external mutation): mark function as io
  --> <input>:3:17
   |
 3 | def g = ag.grad(fn (x: double): double -> (steps += 1; x * x), 2.0)
   |                 ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## E0246: std/nn optimizer or norm over non-differentiable parameter tree rejected

```babble
def nn = import("std/nn")
def n = nn.globalNorm("not a parameter tree")
```

```diagnostic
error[E0246]: Autograd type error: parameter type string has no differentiable floating-point leaves
  --> <input>:3:23
   |
 3 | def n = nn.globalNorm("not a parameter tree")
   |                       ^^^^^^^^^^^^^^^^^^^^^^
```
