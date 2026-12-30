# Factories, fills, and views of arrays with a one-axis shape

References: `BIP108` (`BIP108-D1`, `BIP108-D3`, `BIP108-D7`).

```babble
# babble preamble
def Pt = record (x: int, y: int)
```

```skip
babblebabble: rejects a valid program
interpreter-lean: unsupported: 'array'; unsupported: float literal; expects a compile-time diagnostic
```

## A static one-axis shape builds an ordinary array

```babble
def i = (array of (int, 3))()
def f = (array of (float16, 2))()
def g = (array of (bfloat16, 2))()
def p = (array of (Pt?, 2))()
assert(i.size() == 3 and i.at(2) == 0 and f.at(1) == 0.0f16 and g.at(0) == 0.0bf16)
assert(p.size() == 2 and p.at(1) == null)
```

## A static one-axis shape takes an initial value

```babble
def i = (array of (int, 3))(init: 7)
def f = (array of (float16, 2))(init: 1.5f16)
def g = (array of (bfloat16, 2))(init: 2.5bf16)
def p = (array of (Pt, 2))(init: Pt(1, 2))
def e = (array of (int, 0))(init: 7)
assert(i.at(2) == 7 and f.at(1) == 1.5f16 and g.at(0) == 2.5bf16)
assert(p.at(1) == Pt(1, 2) and e.size() == 0)
```

## A static one-axis shape calls its function once for each index

```babble
def i = (array of (int, 4))(fn (k) -> (k * k))
def p = (array of (Pt, 2))(fn (k) -> (Pt(k, -k)))
assert(i == (array of int).of(0, 1, 4, 9) and p.at(1) == Pt(1, -1))
```

## A static one-axis shape lists its elements

```babble
def i = (array of (int, 3)).of(4, 5, 6)
def f = (array of (float16, 2)).of(1.0f16, 2.0f16)
def g = (array of (bfloat16, 2)).of(1.0bf16, 2.0bf16)
def p = (array of (Pt, 2)).of(Pt(1, 2), Pt(3, 4))
def s = (array of (string, dyn)).of("a", "b")
assert(i.at(2) == 6 and f.at(1) == 2.0f16 and g.at(1) == 2.0bf16)
assert(p.at(1) == Pt(3, 4) and s.size() == 2)
```

## One-axis metadata reads the length

```babble
def a = (array of int).of(1, 2, 3, 4)
def s = a.slice((0..<4).step(2))
assert(a.rank() == 1 and a.dim(0) == 4 and a.dim(-1) == 4 and a.isContiguous())
assert(s.rank() == 1 and s.dim(0) == 2 and not s.isContiguous() and a.slice(0..<2).isContiguous())
assert(a.shape() == (array of int).of(4) and s.shape() == (array of int).of(2))
```

## One-axis views keep their elements

```babble
def a = (array of int).of(1, 2, 3, 4)
def m = a.reshapeView of (2, 2) ()
def s = a.slice(0..<4).reshapeView of (4) ()
assert(m.at(1, 0) == 3 and s.at(3) == 4 and a.flattenView().at(1) == 2)
assert(a.slice(1..<3).flattenView().at(0) == 2 and a.permute(0).at(1) == 2)
assert(a.sliceAxis(0, 1..<3).at(0) == 2 and a.slice(1..<4).sliceAxis(0, 1..<2).at(0) == 3)
```

## One-axis splitAt and chunks take an axis

```babble
def a = (array of int).of(1, 2, 3, 4, 5)
def (l, r) = a.splitAt(0, 2)
def (m, n) = a.slice(1..<5).splitAt(-1, 1)
var sums = ""
for c in a.chunks(0, 2) do (sums += c.size())
for c in a.slice(0..<3).chunks(0, 2) do (sums += c.at(0))
assert(l.size() == 2 and r.at(0) == 3 and m.at(0) == 2 and n.size() == 3)
assert(sums == "22113")
```
