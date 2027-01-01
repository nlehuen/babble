# Slices over the storage of half-float tensors

References: `BIP108-D2`, `BIP108-D4`.

```babble
# babble preamble
def items of T = fn (s: slice of shared T): list of T -> (
    def l = list of T ()
    for i in 0..<s.size() do (l.add(s.at(i)))
    l
)
```

```skip
interpreter-lean: unsupported: 'array'; unsupported: 'overload'
babblebabble: has no tensor runtime
```

## A slice of a float16 or bfloat16 tensor makes an array of them

```babble
def t = (tensor of (float16, 3)).of(1.0f16, 2.5f16, -4.0f16)
def b = (tensor of (bfloat16, 3)).of(1.0bf16, 2.5bf16, -4.0bf16)
assert(string(t.asSlice()!.toArray()) == "[1.0, 2.5, -4.0]")
assert(string(b.asSlice()!.toArray()) == "[1.0, 2.5, -4.0]")
```

## A generic function reads half-float storage

```babble
def t = (tensor of (float16, 3)).of(1.0f16, 2.5f16, -4.0f16)
def b = (tensor of (bfloat16, 3)).of(1.0bf16, 2.5bf16, -4.0bf16)
assert(string(items(t.asSlice()!)) == "[1.0, 2.5, -4.0]")
assert(string(items(b.asSlice()!.slice(1..<3))) == "[2.5, -4.0]")
```

## A generic loop visits half-float storage

```babble
def sum of T = fn (s: slice of shared T, f: fn (int, T): int): int -> (
    var n = 0
    for x in s do (n = f(n, x))
    n
)
def t = (tensor of (float16, 2)).of(1.0f16, 2.5f16)
def b = (tensor of (bfloat16, 2)).of(4.0bf16, 2.5bf16)
assert(sum(t.asSlice()!, fn (n: int, x: float16): int -> (n * 10 + int(x))) == 12)
assert(sum(b.asSlice()!, fn (n: int, x: bfloat16): int -> (n * 10 + int(x))) == 42)
```

## A typed loop reads and writes half floats of an array and of a tensor

```babble
def twice = fn (s: slice of bfloat16, d: mut slice of bfloat16): void -> (
    for i in 0..<s.size() do (if i < d.size() then (d.at(i) = s.at(i) * 2bf16))
)
def b = (tensor of (bfloat16, 2)).of(4bf16, 2.5bf16)
def d = array of bfloat16 (2)
twice(b.asSlice()!, d.asSliceMut())
assert(string(d) == "[8.0, 5.0]")
twice(d.copyOf().asSlice(), d.asSliceMut())
assert(string(d) == "[16.0, 10.0]")
```

## A typed sum over float16 storage

```babble
def sum = fn (s: slice of float16): float16 -> (
    var t = 0.0f16
    for i in 0..<s.size() do (t += s.at(i))
    t
)
def t = (tensor of (float16, 3)).of(1.0f16, 2.5f16, 4.0f16)
def a = (array of float16).of(1.5f16, 2.0f16)
assert(sum(t.asSlice()!) == 7.5f16 and sum(t.asSlice()!.slice((0..<3).step(2))) == 5.0f16)
assert(sum(a.asSlice()) == 3.5f16)
```
