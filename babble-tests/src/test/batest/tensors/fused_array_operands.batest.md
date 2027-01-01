# Arrays and slices as operands of fused tensor loops

A fused loop reads the `float` elements of an array or slice in place when they are one whole dense
block of the right shape, and goes through a tensor view otherwise. Both must give the same result.

References: `BIP108-D2`, `BIP108-D12`, `BIP090-I2`, `TensorRuntimeBridge.checkDenseFloatSeq`.

```babble
# babble preamble
def blend = fn (x: tensor of (float, 2, 3), s: slice of (float, 2, 3)): tensor of (float, 2, 3) -> ((x * 2.0f + s) * 0.5f)
def add = fn (x: tensor of (float, 2, 3), a: array of (float, 2, 3)): tensor of (float, 2, 3) -> ((x * 2.0f + a) * 0.5f)
def x = (tensor of (float, 2, 3)).ones()
```

```skip
interpreter-lean: unsupported: 'array'; unsupported: float literal
babblebabble: has no tensor runtime
```

## A whole array and a whole slice of it

```babble
def a = array of float (2, 3, fn (r: int, c: int): float -> (float(r * 3 + c)))
def want = "[[1.0, 1.5, 2.0], [2.5, 3.0, 3.5]]"
assert(string(add(x, a).toArray()) == want)
assert(string(blend(x, a.asSlice()).toArray()) == want)
```

## A slice that is part of an array

```babble
def a = array of float (4, 3, fn (r: int, c: int): float -> (float(r * 3 + c)))
assert(string(blend(x, a.slice(0..<2, _)).toArray()) == "[[1.0, 1.5, 2.0], [2.5, 3.0, 3.5]]")
assert(string(blend(x, a.slice(1..<3, _)).toArray()) == "[[2.5, 3.0, 3.5], [4.0, 4.5, 5.0]]")
```

## A transposed slice

```babble
def a = array of float (3, 2, fn (r: int, c: int): float -> (float(c * 3 + r)))
assert(string(blend(x, a.transpose()).toArray()) == "[[1.0, 1.5, 2.0], [2.5, 3.0, 3.5]]")
```

## An operand with one axis

```babble
def t = (tensor of (float, 3)).ones()
def mix = fn (s: slice of (float, 3)): string -> (
    string(((t + s) * 2.0f).toArray())
)
def a = array of float (6, fn (i: int): float -> (float(i)))
assert(mix(a.slice(0..<3)) == "[2.0, 4.0, 6.0]")
assert(mix(a.slice((0..<6).step(2))) == "[2.0, 6.0, 10.0]")
```

## A whole array with one axis

```babble
def t = (tensor of (float, 3)).ones()
def mix = fn (a: array of (float, 3)): string -> (
    string(((t + a) * 2.0f).toArray())
)
assert(mix((array of float).of(0.0f, 1.0f, 2.0f)) == "[2.0, 4.0, 6.0]")
assert(mix((array of float).of(4.0f, 5.0f, 6.0f)) == "[10.0, 12.0, 14.0]")
```
