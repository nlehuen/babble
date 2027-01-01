# Runtime type tests and casts on shaped arrays, slices, and tensors

References: `BIP108` (`BIP108-D1`, `BIP108-D9`, `BIP108-D11`).

```babble
# babble preamble
def Pt = record (x: int, y: int)
```

```skip
interpreter-lean: unsupported: 'array'; unsupported: function with array; unsupported: float literal
```

## A rank-1 array matches its length and any dynamic length

```babble
def a: any = (array of int).of(1, 2, 3)
literally (assert(a is array of (int, 3)))
literally (assert(a is array of (int, dyn)))
literally (assert(a is array of int))
literally (assert(not (a is array of (int, 4))))
literally (assert(not (a is array of (int, 1, 3))))
literally (assert(not (a is array of (long, 3))))
```

## A 2-D array matches its exact shape and partly dynamic ones

```babble
def a: any = (array of (int, 2, 3))()
literally (assert(a is array of (int, 2, 3)))
literally (assert(a is array of (int, dyn, 3)))
literally (assert(a is array of (int, dyn, dyn)))
```

## A 2-D array matches no other shape or element type

```babble
def a: any = (array of (int, 2, 3))()
literally (assert(not (a is array of (int, 3, 3))))
literally (assert(not (a is array of (int, dyn, 2))))
literally (assert(not (a is array of (int, dyn, dyn, dyn))))
literally (assert(not (a is array of int)))
literally (assert(not (a is array of (float, 2, 3))))
literally (assert(not (a is slice of (int, 2, 3))))
```

## Half-float arrays match their own element type only

```babble
def f: any = (array of (float16, 2, 2))()
def b: any = (array of (bfloat16, 2, 2))()
literally (assert(f is array of (float16, 2, 2)))
literally (assert(b is array of (bfloat16, dyn, 2)))
```

## Half-float arrays match no other element type

```babble
def f: any = (array of (float16, 2, 2))()
def b: any = (array of (bfloat16, 2, 2))()
literally (assert(not (f is array of (bfloat16, 2, 2))))
literally (assert(not (b is array of (float16, dyn, 2))))
literally (assert(not (f is array of (short, 2, 2))))
literally (assert(not (b is array of (float, 2, 2))))
```

## Record arrays match by shape and warn that the element test is partial

```babble
# skip babblebabble: reports a different diagnostic
def a: any = (array of (Pt, 1, 2)).of(Pt(1, 2), Pt(3, 4))
literally (assert(a is array of (Pt, dyn, 2)))
```

```diagnostic
warning[W0003]: Unchecked cast: array of (Pt, dyn, 2)
  --> <input>:3:19
   |
 3 | literally (assert(a is array of (Pt, dyn, 2)))
   |                   ^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Record arrays match no other shape

```babble
# skip babblebabble: reports a different diagnostic
def a: any = (array of (Pt, 1, 2)).of(Pt(1, 2), Pt(3, 4))
literally (assert(not (a is array of (Pt, 2, 1))))
```

```diagnostic
warning[W0003]: Unchecked cast: array of (Pt, 2, 1)
  --> <input>:3:24
   |
 3 | literally (assert(not (a is array of (Pt, 2, 1))))
   |                        ^^^^^^^^^^^^^^^^^^^^^^^^
```

## A rank-1 slice matches its length and element type

```babble
def s: any = (array of int).of(1, 2, 3, 4).slice((0..<4).step(2))
literally (assert(s is slice of int))
literally (assert(s is slice of (int, 2)))
literally (assert(s is slice of (int, dyn)))
literally (assert(not (s is slice of (int, 4))))
literally (assert(not (s is slice of (int, 1, 2))))
literally (assert(not (s is slice of long)))
literally (assert(not (s is array of int)))
```

## A 2-D slice matches its exact shape and partly dynamic ones

```babble
def s: any = (array of (int, 2, 3))().transpose()
literally (assert(s is slice of (int, 3, 2)))
literally (assert(s is slice of (int, dyn, 2)))
literally (assert(s is slice of (int, dyn, dyn)))
```

## A 2-D slice matches no other shape or element type

```babble
def s: any = (array of (int, 2, 3))().transpose()
literally (assert(not (s is slice of (int, 2, 3))))
literally (assert(not (s is slice of int)))
literally (assert(not (s is slice of (float, 3, 2))))
literally (assert(not (s is array of (int, 3, 2))))
```

## Half-float slices match their own element type only

```babble
def f: any = (array of (float16, 2, 2))().asSlice()
def b: any = (array of bfloat16).of(1.0bf16, 2.0bf16).asSlice()
def g: any = (array of float16).of(1.0f16).asSlice()
literally (assert(f is slice of (float16, 2, 2)))
literally (assert(b is slice of bfloat16))
literally (assert(g is slice of float16))
```

## Half-float slices match no other element type

```babble
def f: any = (array of (float16, 2, 2))().asSlice()
def b: any = (array of bfloat16).of(1.0bf16, 2.0bf16).asSlice()
def g: any = (array of float16).of(1.0f16).asSlice()
literally (assert(not (f is slice of (bfloat16, 2, 2))))
literally (assert(not (b is slice of float16)))
literally (assert(not (g is slice of bfloat16)))
```

## Tensors match by dtype, rank, and extents

```babble
# skip babblebabble: has no tensor runtime
def n: any = 1
def t: any = (tensor of (float, 2, 3)).ones()
literally (assert(t is tensor of (float, 2, 3)))
literally (assert(t is tensor of (float, dyn, 3)))
literally (assert(not (t is tensor of (double, 2, 3))))
literally (assert(not (t is tensor of (float, 6))))
literally (assert(not (t is tensor of (float, 2, 4))))
literally (assert(not (n is tensor of (float, 2, 3))))
```

## A cast to a matching shape keeps the elements

```babble
def a: any = (array of (int, 2, 2)).of(1, 2, 3, 4)
def s: any = (array of (int, 2, 2)).of(1, 2, 3, 4).transpose()
def b = a as array of (int, dyn, 2)
def t = s as slice of (int, 2, 2)
assert(b.at(1, 0) == 3 and t.at(1, 0) == 2)
```

## A nullable shape accepts null and rejects other shapes

```babble
def none = fn (): any? -> (literally (null))
literally (assert(none() is (array of (int, 2, 2))?))
literally (assert(not (none() is array of (int, 2, 2))))
literally (assert(none() is (slice of (int, 2, 2))?))
literally (assert(not (none() is slice of (int, 2, 2))))
```

## A cast to another slice shape reports both types

```babble
# skip babblebabble: behaves differently at run time
def v: any = (array of (int, 2, 3))().asSlice()
discard(v as slice of (int, 3, 2))
```

```error
Type error: expected slice of (int, 3, 2), got slice of (int, 2, 3)
```

## A cast to another half-float element type reports both types

```babble
def v: any = (array of (float16, 2, 2))()
discard(v as array of (bfloat16, 2, 2))
```

```error
Type error: expected array of (bfloat16, 2, 2), got array of (float16, 2, 2)
```

## is compares an array with sizes named by a dim parameter

```babble
# skip babblebabble: behaves differently at run time
def f = fn of (n: dim) (like: array of (int, n), x: any): bool -> (x is array of (int, n, n))
def v: array of (int, 2) = array.of(1, 2)
assert(f(v, array of int (2, 2)) and not f(v, array of int (2, 3)) and not f(v, array of int (3, 2)))
```

## is compares a tensor with sizes named by a dim parameter

```babble
# skip babblebabble: has no tensor runtime
def f = fn of (n: dim) (like: array of (int, n), x: any): bool -> (x is tensor of (float, n, n))
def v: array of (int, 2) = array.of(1, 2)
assert(f(v, (tensor of (float, 2, 2)).ones()) and not f(v, (tensor of (float, 2, 3)).ones()))
```

## as rejects an array whose size differs from a dim parameter

```babble
# skip babblebabble: behaves differently at run time
def f = fn of (n: dim) (like: array of (int, n), x: any): int -> ((x as array of (int, n, dyn)).dim(1))
def v: array of (int, 2) = array.of(1, 2)
assert(f(v, array of int (2, 5)) == 5)
def bad = try (f(v, array of int (3, 5))) catch (-1)
assert(bad == -1)
```

## A dim parameter is read from the tensor that is not null

```babble
# skip babblebabble: has no tensor runtime
def f = fn of (n: dim) (a: (tensor of (float, n))?, b: tensor of (float, n)): int -> (n + (if a == null then (0) else (1)))
def t = (tensor of (float, 3)).ones()
assert(f(null, t) == 3 and f(t, t) == 4)
```

## A dim parameter is read from the slice that is not null

```babble
# skip babblebabble: behaves differently at run time
def f = fn of (n: dim) (a: (array of (int, n))?, b: slice of (int, n)): int -> (n + (if a == null then (0) else (1)))
def v: array of (int, 3) = array.of(1, 2, 3)
assert(f(null, v.asSlice()) == 3 and f(v, v.asSlice()) == 4)
```
