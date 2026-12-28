# Bitwise operator type and effect soundness (BIP051-I0)

```skip
interpreter-lean: expects a front-end error
```

## Reject bitwise complement on float and double

```babble
def x: double = 1.5
~x
```

```diagnostic
error[E0201]: Not an integer: x
  --> <input>:2:2
   |
 2 | ~x
   |  ^
```

## Reject bitwise complement on bool

```babble
~true
```

```diagnostic
error[E0201]: Not an integer: true
  --> <input>:1:2
   |
 1 | ~true
   |  ^^^^
```

## Reject bitwise AND on float and int

```babble
def x: float = 1.0f
x & 1
```

```diagnostic
error[E0201]: Not an integer: x
  --> <input>:2:1
   |
 2 | x & 1
   | ^
```

## Reject mixed int and bool bitwise OR

```babble
1 | true
```

```diagnostic
error[E0201]: Not an integer: true
  --> <input>:1:5
   |
 1 | 1 | true
   |     ^^^^
```

## Reject shifts on bool

```babble
true << 1
```

```diagnostic
error[E0201]: Not an integer: true
  --> <input>:1:1
   |
 1 | true << 1
   | ^^^^
```

## Reject shift with double count

```babble
1 << 2.0
```

```diagnostic
error[E0201]: Not an integer: 2.0
  --> <input>:1:6
   |
 1 | 1 << 2.0
   |      ^^^
```

## Reject mut bitwise operator method on frozen receiver

```babble
# skip babblebabble: accepts an invalid program
def MutBits = class (var v: int) (
    def bitOr = fn mut (n: int): int -> (this.v |= n; this.v)
)
def f = fn io (b: shared MutBits): int -> (b | 1)
```

```diagnostic
error[E0124]: Cannot mutate parameter b (operator method bitOr): mark parameter as mut b
  --> <input>:4:44
   |
 4 | def f = fn io (b: shared MutBits): int -> (b | 1)
   |                                            ^^^^^

error[E0312]: Cannot call mut method bitOr on const shared value
  --> <input>:4:44
   |
 4 | def f = fn io (b: shared MutBits): int -> (b | 1)
   |                                            ^^^^^
```

## Reject io bitwise operator method inside pure function

```babble
# skip babblebabble: accepts an invalid program
def IoBits = class (def v: int) (
    def bitAnd = fn io (n: int): int -> (print("PWNED!"); this.v & n)
)
def f = fn (b: IoBits): int -> (b & 1)
```

```diagnostic
error[E0301]: Function f violates pure guarantee (performs I/O or external mutation): mark function as io
  --> <input>:4:9
   |
 4 | def f = fn (b: IoBits): int -> (b & 1)
   |         ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Reject runtime non-integer on dynamic any bitwise op

```babble
def x: any = "bad"
x | 1
```

```diagnostic
error[E0201]: Not an integer: x
  --> <input>:2:1
   |
 2 | x | 1
   | ^
```

## Reject runtime non-integer on dynamic any bitNot

```babble
def x: any = 1.5
~x
```

```diagnostic
error[E0201]: Not an integer: x
  --> <input>:2:2
   |
 2 | ~x
   |  ^
```

## Reject io bitNot operator method inside pure function

```babble
# skip babblebabble: accepts an invalid program
def IoNot = class (def v: int) (
    def bitNot = fn io (): int -> (print("PWNED!"); ~this.v)
)
def f = fn (c: IoNot): int -> (~c)
```

```diagnostic
error[E0301]: Function f violates pure guarantee (performs I/O or external mutation): mark function as io
  --> <input>:4:9
   |
 4 | def f = fn (c: IoNot): int -> (~c)
   |         ^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Reject mut bitNot operator method on frozen receiver

```babble
# skip babblebabble: accepts an invalid program
def MutNot = class (var v: int) (
    def bitNot = fn mut (): int -> (this.v = ~this.v; this.v)
)
def f = fn io (c: shared MutNot): int -> (~c)
```

```diagnostic
error[E0124]: Cannot mutate parameter c (operator method bitNot): mark parameter as mut c
  --> <input>:4:43
   |
 4 | def f = fn io (c: shared MutNot): int -> (~c)
   |                                           ^^

error[E0312]: Cannot call mut method bitNot on const shared value
  --> <input>:4:43
   |
 4 | def f = fn io (c: shared MutNot): int -> (~c)
   |                                           ^^
```

## Reject io shift operator method in compound assignment inside pure function

```babble
# skip babblebabble: accepts an invalid program
def IoShl = class (def v: int) (
    def shl = fn io (n: int): IoShl -> (print("PWNED!"); IoShl(this.v << n))
)
def f = fn (c: IoShl): int -> (var x = c; x <<= 1; x.v)
```

```diagnostic
error[E0301]: Function f violates pure guarantee (performs I/O or external mutation): mark function as io
  --> <input>:4:9
   |
 4 | def f = fn (c: IoShl): int -> (var x = c; x <<= 1; x.v)
   |         ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Reject frozen argument to unique operator parameter

```babble
# skip babblebabble: accepts an invalid program
def Box = class (var v: int)
def Consumer = class () (
    def bitAnd = fn (b: mut unique Box): int -> (b.v)
)
def f = fn (c: Consumer, b: shared Box): int -> (c & b)
```

```diagnostic
error[E0124]: Argument for unique parameter of operator method bitAnd cannot be frozen
  --> <input>:5:54
   |
 5 | def f = fn (c: Consumer, b: shared Box): int -> (c & b)
   |                                                      ^
```

## Reject moving borrowed parameter into unique operator parameter

```babble
# skip babblebabble: accepts an invalid program
def Box = class (var v: int)
def Consumer = class () (
    def bitOr = fn (b: mut unique Box): int -> (b.v)
)
def f = fn (c: Consumer, b: Box): int -> (c | b)
```

```diagnostic
error[E0124]: Borrowed parameter b escapes via operator method bitOr: mark parameter as shared b
  --> <input>:5:43
   |
 5 | def f = fn (c: Consumer, b: Box): int -> (c | b)
   |                                           ^^^^^

error[E0124]: Argument for unique parameter of operator method bitOr must be unique
  --> <input>:5:47
   |
 5 | def f = fn (c: Consumer, b: Box): int -> (c | b)
   |                                               ^
```

## Reject frozen argument to mut operator parameter

```babble
# skip babblebabble: accepts an invalid program
def Box = class (var v: int)
def Mutator = class () (
    def bitXor = fn (b: mut Box): int -> (b.v += 1; b.v)
)
def f = fn (m: Mutator, b: shared Box): int -> (m ^ b)
```

```diagnostic
error[E0124]: Cannot mutate parameter b (operator method bitXor): mark parameter as mut b
  --> <input>:5:49
   |
 5 | def f = fn (m: Mutator, b: shared Box): int -> (m ^ b)
   |                                                 ^^^^^

error[E0124]: Cannot pass const shared value to mut parameter of operator method bitXor
  --> <input>:5:53
   |
 5 | def f = fn (m: Mutator, b: shared Box): int -> (m ^ b)
   |                                                     ^
```

## Reject io callback passed to calling operator method in pure function

```babble
# skip babblebabble: accepts an invalid program
def Runner = class (def base: int) (
    def plus = fn calling f (f: fn io (): int): int -> (this.base + f())
)
def bad = fn (r: Runner): int -> (r + (fn io (): int -> (print("PWNED!"); 1)))
```

```diagnostic
error[E0301]: Function bad violates pure guarantee (performs I/O or external mutation): mark function as io
  --> <input>:4:11
   |
 4 | def bad = fn (r: Runner): int -> (r + (fn io (): int -> (print("PWNED!"); 1)))
   |           ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```
