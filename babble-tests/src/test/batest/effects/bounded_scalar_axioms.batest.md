# Bounded Scalar Axioms

Layer 2 scalar bounds in `BIP019` axioms (`BIP047-I6`): curated `String.length(): int(>= 0)`, local `axiom` return bounds that callers may rely on, and local `axiom` parameter bounds that callers must satisfy because the return bounds may depend on them. References: `AxiomBuiltinParser`, `AxiomData`, `JavaNullability`, `JavaTypeBridge`, `JavaCallSolver`.

```skip
interpreter-lean: unsupported: 'axiom'; expects a front-end error; outside the fragment: bounded scalar types; unsupported: char literal
```

## Local axiom return bounds satisfy a bounded definition

```babble
# skip babblebabble: uses Java classes
axiom java.lang.Integer.bitCount: fn pure nothrow (i: int): int(0..32)
def b: int(0..32) = java.lang.Integer.bitCount(255)
assert(b == 8)
```

## Local axiom return bounds make division nothrow

```babble
# skip babblebabble: uses Java classes
axiom java.lang.Integer.bitCount: fn pure nothrow (i: int): int(0..32)
def per = fn nothrow (n: int): int -> (
    def c: int(1..33) = java.lang.Integer.bitCount(n) + 1
    64 // c
)
assert(per(255) == 7 and per(0) == 64)
```

## Long receiver axiom returns a bounded int

```babble
# skip babblebabble: uses Java classes
# skip wasm: not portable: java.lang.Long.signum
axiom java.lang.Long.signum: fn pure nothrow (i: long): int(-1..1)
def s: int(-1..1) = java.lang.Long.signum(-5L)
assert(s == -1)
```

## Local axiom parameter bounds accept satisfying arguments

```babble
# skip babblebabble: uses Java classes
# skip wasm: not portable: java.lang.Integer.signum
axiom java.lang.Integer.signum: fn pure nothrow (i: int(!= 0)): int(-1..1, != 0)
def inv = fn nothrow (n: int): int -> (if n != 0 then (10 // java.lang.Integer.signum(n)) else (0))
assert(inv(5) == 10 and inv(-5) == -10 and inv(0) == 0)
```

## Local axiom parameter bounds reject unconstrained arguments

Without the check, `signum(0)` would be assumed non-zero and `10 // signum(n)` certified `nothrow`.

```babble
# skip babblebabble: expects a front-end error
axiom java.lang.Integer.signum: fn pure nothrow (i: int(!= 0)): int(-1..1, != 0)
def t = fn nothrow (n: int): int -> (10 // java.lang.Integer.signum(n))
```

```diagnostic
error[E0201]: Type error: expected int(!= 0), got int
  --> <input>:2:69
   |
 2 | def t = fn nothrow (n: int): int -> (10 // java.lang.Integer.signum(n))
   |                                                                     ^
```

## Curated string length is non-negative

```babble
# skip verifier-lean: Babble Core does not pass this case
def n: int(>= 0) = "hello".length()
def m: int(>= 0) = "".length()
assert(n == 5 and m == 0)
```

## Byte parameter axiom returns an unsigned int

```babble
# skip babblebabble: uses Java classes
# skip wasm: not portable: java.*
axiom java.lang.Byte.toUnsignedInt: fn pure nothrow (b: byte): int(0..255)
def u: int(0..255) = java.lang.Byte.toUnsignedInt(byte(-1))
assert(u == 255)
```

## Bounded short parameter axiom

```babble
# skip babblebabble: uses Java classes
# skip wasm: not portable: java.*
axiom java.lang.Short.toUnsignedInt: fn pure nothrow (s: short(>= 0)): int(0..32767)
def u: int(0..32767) = java.lang.Short.toUnsignedInt(short(7))
assert(u == 7)
```

## Bounded char parameter axiom

```babble
# skip babblebabble: uses Java classes
# skip wasm: not portable: java.*
axiom java.lang.Character.getNumericValue: fn pure nothrow (c: char('0'..'9')): int(0..9)
def v: int(0..9) = java.lang.Character.getNumericValue('7')
assert(v == 7)
```

## Bounded long parameter axiom

```babble
# skip babblebabble: uses Java classes
axiom java.lang.Long.numberOfTrailingZeros: fn pure nothrow (l: long(!= 0L)): int(0..63)
def z: int(0..63) = java.lang.Long.numberOfTrailingZeros(8L)
assert(z == 3)
```

## Axiom scalar bounds require a discrete scalar

```babble
# skip babblebabble: expects a front-end error
axiom java.lang.String.isEmpty: fn pure nothrow (): bool(> 0)
```

```diagnostic
error[E0239]: Scalar bounds require a discrete scalar type (byte, short, char, int, long)
  --> <input>:1:53
   |
 1 | axiom java.lang.String.isEmpty: fn pure nothrow (): bool(> 0)
   |                                                     ^^^^^^^^^
```
