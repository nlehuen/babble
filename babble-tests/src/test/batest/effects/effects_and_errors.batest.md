# EffectChecker modifier validation, module axioms, Java target errors, algebraic violations, and closure esc...

References: BIP007, BIP016, BIP017, BIP019, EffectChecker

```babble
# babble module=eff_mod.ba
export axiom java.lang.Math.abs: fn pure nothrow
export axiom java.util.List.add: fn mut
export def abs2 = java.lang.Math.abs
```

```babble
# babble preamble
def Box = class (var v: int) (
    def mutThis = fn mut () -> ( this.v += 1 )
)
```

```skip
babblebabble: uses Java classes; expects an error outside the portable checker's scope
```

## Case 1

```babble
# skip interpreter-lean: virtual modules
# skip wasm: not portable: java.*
def em = import("eff_mod.ba")
axiom java.lang.Integer.bitCount: fn io
def myAbs = java.lang.Math.abs
def ext = java.lang.Integer.bitCount
def compute = fn (x: int): int -> ( em.abs2(x) + myAbs(-1) )
assert(compute(-5) == 6)
assert(ext(7) == 3)
```

## Error: pure is the default on functions: only use pure with axiom

```babble
# skip interpreter-lean: expects a front-end error
def f = fn pure (): int -> ( 1 )
```

```diagnostic
error[E0501]: pure is the default on functions: only use pure with axiom
  --> <input>:4:9
   |
 4 | def f = fn pure (): int -> ( 1 )
   |         ^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: axiom requires at least one effect modifier

```babble
# skip interpreter-lean: expects a front-end error
def f = fn axiom (): int -> ( 1 )
```

```diagnostic
error[E0501]: axiom requires at least one effect modifier
  --> <input>:4:9
   |
 4 | def f = fn axiom (): int -> ( 1 )
   |         ^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: axiom must appear first before effect modifiers

```babble
# skip interpreter-lean: expects a front-end error
def f = fn nothrow axiom (): int -> ( 1 )
```

```diagnostic
error[E0010]: Syntax error: unexpected 'axiom'
  --> <input>:4:20
   |
 4 | def f = fn nothrow axiom (): int -> ( 1 )
   |                    ^^^^^ expected '('
   |
   = help: write function/init modifiers in canonical BIP044 order: [axiom] [const|mut] [borrowed|shared] [pure|volatile|io] [nothrow] [threadsafe] [algebraic...] [calling ...]
```

## Error: axiom and io cannot be combined

```babble
# skip interpreter-lean: expects a front-end error
def f = fn axiom io (): int -> ( 1 )
```

```diagnostic
error[E0501]: axiom and io cannot be combined
  --> <input>:4:9
   |
 4 | def f = fn axiom io (): int -> ( 1 )
   |         ^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0501]: axiom requires at least one effect modifier
  --> <input>:4:9
   |
 4 | def f = fn axiom io (): int -> ( 1 )
   |         ^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: io already implies volatile: use io alone

```babble
# skip interpreter-lean: expects a front-end error
def f = fn io volatile (): int -> ( 1 )
```

```diagnostic
error[E0010]: Syntax error: unexpected 'volatile'
  --> <input>:4:15
   |
 4 | def f = fn io volatile (): int -> ( 1 )
   |               ^^^^^^^^ expected '('
   |
   = help: write function/init modifiers in canonical BIP044 order: [axiom] [const|mut] [borrowed|shared] [pure|volatile|io] [nothrow] [threadsafe] [algebraic...] [calling ...]
```

## Error: Duplicate effect modifier: nothrow

```babble
# skip interpreter-lean: expects a front-end error
def f = fn nothrow nothrow (): int -> ( 1 )
```

```diagnostic
error[E0010]: Syntax error: unexpected 'nothrow'
  --> <input>:4:20
   |
 4 | def f = fn nothrow nothrow (): int -> ( 1 )
   |                    ^^^^^^^ expected '('
   |
   = help: write function/init modifiers in canonical BIP044 order: [axiom] [const|mut] [borrowed|shared] [pure|volatile|io] [nothrow] [threadsafe] [algebraic...] [calling ...]
```

## Error: Duplicate parameter modifier: mut

```babble
# skip interpreter-lean: expects a front-end error
def f = fn (x: mut mut Box): int -> ( x.v )
```

```diagnostic
error[E0010]: Syntax error: unexpected 'mut'
  --> <input>:4:20
   |
 4 | def f = fn (x: mut mut Box): int -> ( x.v )
   |                    ^^^ unexpected 'mut'
   |
   = help: write function/init modifiers in canonical BIP044 order: [axiom] [const|mut] [borrowed|shared] [pure|volatile|io] [nothrow] [threadsafe] [algebraic...] [calling ...]
```

## Error: Duplicate parameter modifier: shared

```babble
# skip interpreter-lean: expects a front-end error
def f = fn (x: shared shared Box): int -> ( 0 )
```

```diagnostic
error[E0010]: Syntax error: unexpected 'shared'
  --> <input>:4:23
   |
 4 | def f = fn (x: shared shared Box): int -> ( 0 )
   |                       ^^^^^^ unexpected 'shared'
   |
   = help: write function/init modifiers in canonical BIP044 order: [axiom] [const|mut] [borrowed|shared] [pure|volatile|io] [nothrow] [threadsafe] [algebraic...] [calling ...]
```

## Error: mut on a function requires a receiver (this): mark mutated parameter...

```babble
# skip interpreter-lean: expects a front-end error
def f = fn mut (): int -> ( 1 )
```

```diagnostic
error[E0303]: mut on a function requires a receiver (this): mark mutated parameters with mut
  --> <input>:4:9
   |
 4 | def f = fn mut (): int -> ( 1 )
   |         ^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: shared on a function requires a receiver (this): mark escaping param...

```babble
# skip interpreter-lean: expects a front-end error
def f = fn shared (): int -> ( 1 )
```

```diagnostic
error[E0304]: shared on a function requires a receiver (this): mark escaping parameters with shared
  --> <input>:4:9
   |
 4 | def f = fn shared (): int -> ( 1 )
   |         ^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: axiom is not allowed in a function type

```babble
# skip interpreter-lean: expects a front-end error
def f: fn axiom pure (): int = fn (): int -> ( 1 )
```

```diagnostic
error[E0501]: axiom is not allowed in a function type
  --> <input>:4:8
   |
 4 | def f: fn axiom pure (): int = fn (): int -> ( 1 )
   |        ^^^^^^^^^^^^^^^^^^^^^
```

## Case 13

```babble
def f: fn io (): int = fn io (): int -> ( println("ok"); 1 )
assert(f() == 1)
```

```stdout
ok
```

## pure + mut on parameter

```babble
# skip interpreter-lean: expects a front-end error
def f = fn axiom pure (x: mut int): int -> ( 1 )
```

```diagnostic
error[E0302]: pure and mut are mutually exclusive: use mut (or volatile mut)
  --> <input>:4:9
   |
 4 | def f = fn axiom pure (x: mut int): int -> ( 1 )
   |         ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0303]: Capability modifier 'mut' not allowed on deeply immutable type: int
  --> <input>:4:27
   |
 4 | def f = fn axiom pure (x: mut int): int -> ( 1 )
   |                           ^^^
```

## pure + mut on receiver (this)

```babble
# skip interpreter-lean: expects a front-end error
def C = class () (
    def m = fn axiom mut pure (): int -> ( 1 )
)
```

```diagnostic
error[E0302]: pure and mut are mutually exclusive: use mut (or volatile mut)
  --> <input>:5:13
   |
 5 |     def m = fn axiom mut pure (): int -> ( 1 )
   |             ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## axiom inside a verified constrained function

```babble
# skip interpreter-lean: expects a front-end error
def f = fn (): int -> (
    axiom java.lang.Math.abs: fn pure
    1
)
```

```diagnostic
error[E0501]: axiom declaration is not allowed inside a verified constrained function
  --> <input>:5:5
   |
 5 |     axiom java.lang.Math.abs: fn pure
   |     ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Case 17

```babble
def idemp = fn nothrow idempotent (x: int): int -> ( x )
def comm = fn nothrow commutative (a: double, b: double): double -> ( a + b )
def assoc = fn nothrow associative (a: int, b: int): int -> ( a + b )
assert(idemp(3) == 3)
assert(comm(1.0, 2.0) == 3.0)
assert(assoc(1, 2) == 3)
```

## Case 18

```babble
def inj = fn nothrow injective (x: int): int -> ( -x )
def monoD = fn nothrow monotone (x: double): double -> ( x * 2.0 )
assert(inj(4) == -4)
assert(monoD(3.0) == 6.0)
```

## Error: Function badComm declared commutative violates commutative guarantee

```babble
# skip interpreter-lean: expects a front-end error
def badComm = fn commutative (a: int, b: int): int -> ( a - b )
```

```diagnostic
error[E0309]: Function badComm declared commutative violates commutative guarantee
  --> <input>:4:15
   |
 4 | def badComm = fn commutative (a: int, b: int): int -> ( a - b )
   |               ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: Function badAssoc declared associative violates associative guarantee

```babble
# skip interpreter-lean: expects a front-end error
def badAssoc = fn associative (a: string, b: string): string -> ( a + b + "!" )
```

```diagnostic
error[E0309]: Function badAssoc declared associative violates associative guarantee
  --> <input>:4:16
   |
 4 | def badAssoc = fn associative (a: string, b: string): string -> ( a + b + "!" )
   |                ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: Function badIdemp declared idempotent violates idempotent guarantee

```babble
# skip interpreter-lean: expects a front-end error
def badIdemp = fn idempotent (x: int): int -> ( x + 1 )
```

```diagnostic
error[E0309]: Function badIdemp declared idempotent violates idempotent guarantee
  --> <input>:4:16
   |
 4 | def badIdemp = fn idempotent (x: int): int -> ( x + 1 )
   |                ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: Function badInj declared injective violates injective guarantee

```babble
# skip interpreter-lean: expects a front-end error
def badInj = fn injective (x: int): int -> ( x * 0 )
```

```diagnostic
error[E0309]: Function badInj declared injective violates injective guarantee
  --> <input>:4:14
   |
 4 | def badInj = fn injective (x: int): int -> ( x * 0 )
   |              ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## SAM callback propagation: io lambda inside pure-by-default function violates pure

```babble
# skip interpreter-lean: expects a front-end error
def l: mut java.util.List of int = java.util.ArrayList()
l.add(1)
def p = fn (xs: java.util.List of int) -> (
    xs.forEach(fn (x) -> ( println(x) ))
)
```

```diagnostic
error[E0301]: Function p violates pure guarantee (performs I/O or external mutation): mark function as io
  --> <input>:6:9
   |
 6 | | def p = fn (xs: java.util.List of int) -> (
 7 | |     xs.forEach(fn (x) -> ( println(x) ))
 8 | | )
   | |^
```

## Returning a closure capturing this is return-through-borrow of this (BIP017-D6)

```babble
def C = class (var v: int) (
    def escape = fn (): fn (): int -> ( fn () -> ( this.v ) )
)
assert(C(4).escape()() == 4)
```

## Error: Borrowed parameter x escapes via outer variable sink: mark parameter...

```babble
# skip interpreter-lean: expects a front-end error
var sink: Box? = null
def leak = fn io (x: Box) -> ( sink = x )
```

```diagnostic
error[E0304]: Borrowed parameter x escapes via outer variable sink: mark parameter as shared x
  --> <input>:5:32
   |
 5 | def leak = fn io (x: Box) -> ( sink = x )
   |                                ^^^^^^^^
```

## Error: Inner closure mutates this: enclosing function is not declared mut

```babble
# skip interpreter-lean: expects a front-end error
def C = class (var v: int) (
    def bad = fn () -> (
        def inner = fn mut () -> ( this.v += 1 )
        inner()
    )
)
```

```diagnostic
error[E0303]: Inner closure mutates this: enclosing function is not declared mut
  --> <input>:6:21
   |
 6 |         def inner = fn mut () -> ( this.v += 1 )
   |                     ^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0303]: Cannot mutate this (bound mut method inner): function is not declared mut
  --> <input>:7:9
   |
 7 |         inner()
   |         ^^^^^^^

error[E0306]: Cannot call mut method on const borrowed value
  --> <input>:7:9
   |
 7 |         inner()
   |         ^^^^^^^
```

## Error: Cannot mutate parameter b (mut method b.mutThis): mark parameter as ...

```babble
# skip interpreter-lean: expects a front-end error
def g = fn (b: Box) -> ( b.mutThis() )
```

```diagnostic
error[E0306]: Cannot call mut method on const borrowed value
  --> <input>:4:26
   |
 4 | def g = fn (b: Box) -> ( b.mutThis() )
   |                          ^^^^^^^^^^^
```
