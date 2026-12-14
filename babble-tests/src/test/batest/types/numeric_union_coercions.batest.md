# Numeric widening into unions: the derivation's coercion is the conversion

References: BIP010 §4.1 (`TypeAlgebra.coercion`, `Coercion.wideningRank`), BIP008-D6 (numeric widening).

A narrower number flows into a union through the first member that accepts it, and the value is converted to exactly that member, so it inhabits the declared type in every mode. When the source is itself a union, a member kept as it is raises the conversion so that no value is narrowed.

```babble
;; babble preamble
def cls = fn io (x: any?): string -> ( string(classof(x)) )
def intOrDouble = fn volatile (asInt: bool): int | double -> ( if asInt then (1) else (2.5) )
```

```skip
interpreter-lean: unsupported: 'string'
```

## An int declared long | double becomes a long

```babble
;; skip babblebabble: uses Java classes
def x: long | double = 1
assert(x is long and cls(x) == "java.lang.Long" and x == 1L)
```

## Member order decides: double | long widens the int to double

```babble
;; skip babblebabble: uses Java classes
def x: double | long = 1
assert(x is double and cls(x) == "java.lang.Double")
```

## A byte declared int | long becomes an int

```babble
;; skip babblebabble: uses Java classes
def b: byte = 1
def y: int | long = b
assert(y is int and cls(y) == "java.lang.Integer")
```

## Narrowing away the widened member leaves the other one

```babble
def x: long | double = 1
def r: double = if x is long then (0.0) else (x + 0.5)
assert(r == 0.0)
```

## Nullable and three-way unions widen to their first numeric member

```babble
;; skip babblebabble: uses Java classes
def x: (long | double)? = 1
def y: string | long | double = 7
assert(cls(x) == "java.lang.Long" and cls(y) == "java.lang.Long")
```

## Returns, for-loop variables and generic results widen the same way

```babble
;; skip babblebabble: uses Java classes
def f = fn (): long | double -> ( 1 )
def id of T = fn (x: T): T -> ( x )
def g: long | double = id(1)
def xs = list of int ()
xs.add(1)
for x: long | double in xs then ( assert(cls(x) == "java.lang.Long") )
assert(cls(f()) == "java.lang.Long" and cls(g) == "java.lang.Long")
```

## A kept double raises an int | double source to double, never narrowing

```babble
;; skip babblebabble: uses Java classes
def x: long | double = intOrDouble(false)
def y: long | double = intOrDouble(true)
assert(cls(x) == "java.lang.Double" and x == 2.5)
assert(cls(y) == "java.lang.Double" and y == 1.0)
```

## A member already in the target is kept as it is

```babble
;; skip babblebabble: uses Java classes
def x: int | long = 1
assert(cls(x) == "java.lang.Integer")
```

## A wider value of a kept type-variable member is never narrowed

`x` widens into `short | T`, a `byte` to `short`, while a `T` is kept as it is: here a `long` that a narrowing would truncate to `-31072`.

```babble
;; skip babblebabble: uses Java classes
def f of T = fn (x: byte | T): short | T -> ( x )
def big: long = 100000
def one: byte = 1
assert(f(big) == 100000L and cls(f(big)) == "java.lang.Long")
assert(cls(f(one)) == "java.lang.Short")
```

## A wider value of a kept java.lang.Number member is never narrowed

```babble
;; skip babblebabble: uses Java classes
;; skip wasm, native: not portable: java.lang.Long.valueOf
def big: java.lang.Number = java.lang.Long.valueOf(100000)
def one: byte = 1
def pick = fn volatile (flag: bool): byte | java.lang.Number -> ( if flag then (one) else (big) )
def n: short | java.lang.Number = pick(false)
def b: short | java.lang.Number = pick(true)
assert(cls(n) == "java.lang.Long" and cls(b) == "java.lang.Short")
```
