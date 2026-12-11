# Bitwise operator type and effect soundness (BIP051-I0)

```skip
babblebabble, interpreter-lean: expects a front-end error
```

## Reject bitwise complement on float and double

```babble
def x: double = 1.5
~x
```

```error
Not an integer: x
```

## Reject bitwise complement on bool

```babble
~true
```

```error
Not an integer: true
```

## Reject bitwise AND on float and int

```babble
def x: float = 1.0f
x & 1
```

```error
Not an integer: x
```

## Reject mixed int and bool bitwise OR

```babble
1 | true
```

```error
Not an integer: true
```

## Reject shifts on bool

```babble
true << 1
```

```error
Not an integer: true
```

## Reject shift with double count

```babble
1 << 2.0
```

```error
Not an integer: 2.0
```

## Reject mut bitwise operator method on frozen receiver

```babble
def MutBits = class (var v: int) (
    def bitOr = fn mut (n: int): int -> (this.v |= n; this.v)
)
def f = fn io (b: shared MutBits): int -> (b | 1)
```

```error
Cannot call mut method bitOr on const shared value
```

## Reject io bitwise operator method inside pure function

```babble
def IoBits = class (def v: int) (
    def bitAnd = fn io (n: int): int -> (print("PWNED!"); this.v & n)
)
def f = fn (b: IoBits): int -> (b & 1)
```

```error
Function f violates pure guarantee (performs I/O or external mutation): mark function as io
```

## Reject runtime non-integer on dynamic any bitwise op

```babble
def x: any = "bad"
x | 1
```

```error
Not an integer: x
```

## Reject runtime non-integer on dynamic any bitNot

```babble
def x: any = 1.5
~x
```

```error
Not an integer: x
```

## Reject io bitNot operator method inside pure function

```babble
def IoNot = class (def v: int) (
    def bitNot = fn io (): int -> (print("PWNED!"); ~this.v)
)
def f = fn (c: IoNot): int -> (~c)
```

```error
Function f violates pure guarantee (performs I/O or external mutation): mark function as io
```

## Reject mut bitNot operator method on frozen receiver

```babble
def MutNot = class (var v: int) (
    def bitNot = fn mut (): int -> (this.v = ~this.v; this.v)
)
def f = fn io (c: shared MutNot): int -> (~c)
```

```error
Cannot call mut method bitNot on const shared value
```

## Reject io shift operator method in compound assignment inside pure function

```babble
def IoShl = class (def v: int) (
    def shl = fn io (n: int): IoShl -> (print("PWNED!"); IoShl(this.v << n))
)
def f = fn (c: IoShl): int -> (var x = c; x <<= 1; x.v)
```

```error
Function f violates pure guarantee (performs I/O or external mutation): mark function as io
```

## Reject frozen argument to unique operator parameter

```babble
def Box = class (var v: int) ()
def Consumer = class () (
    def bitAnd = fn (b: mut unique Box): int -> (b.v)
)
def f = fn (c: Consumer, b: shared Box): int -> (c & b)
```

```error
Argument for unique parameter of operator method bitAnd cannot be frozen
```

## Reject moving borrowed parameter into unique operator parameter

```babble
def Box = class (var v: int) ()
def Consumer = class () (
    def bitOr = fn (b: mut unique Box): int -> (b.v)
)
def f = fn (c: Consumer, b: Box): int -> (c | b)
```

```error
Borrowed parameter b escapes via operator method bitOr: mark parameter as shared b
```

## Reject frozen argument to mut operator parameter

```babble
def Box = class (var v: int) ()
def Mutator = class () (
    def bitXor = fn (b: mut Box): int -> (b.v += 1; b.v)
)
def f = fn (m: Mutator, b: shared Box): int -> (m ^ b)
```

```error
Cannot mutate parameter b (operator method bitXor): mark parameter as mut b
```

## Reject io callback passed to calling operator method in pure function

```babble
def Runner = class (def base: int) (
    def plus = fn calling f (f: fn io (): int): int -> (this.base + f())
)
def bad = fn (r: Runner): int -> (r + (fn io (): int -> (print("PWNED!"); 1)))
```

```error
Function bad violates pure guarantee (performs I/O or external mutation): mark function as io
```
