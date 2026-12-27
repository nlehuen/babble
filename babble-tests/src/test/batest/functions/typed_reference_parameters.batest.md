# Typed reference parameters

References: BIP071-D11, BIP071-D12

A parameter of a class, enum, interface, `string` or `array of T` type is typed in WebAssembly signatures (`compiler/wasm_typed_parameters.batest.md`); these cases pass every kind of argument that can reach one, on every engine.

## An interface parameter accepts a record and an object

```babble
def Shape = interface ( def area: fn (): int )
def Sq = record (s: int) implements Shape ( def area = fn (): int -> (this.s * this.s) )
def Ob = (class () implements Shape ( def area = fn (): int -> (7) ))()
def m = fn (x: Shape): int -> (x.area())
assert(m(Sq(3)) + m(Ob) == 16)
```

## A nullable enum parameter accepts null

```babble
# skip verifier-lean: outside the fragment: comparison with null
def Day = enum ( def MON; def TUE )
def f = fn (d: Day?): int -> (if d == null then (-1) else (d.ordinal))
assert(f(null) == -1 and f(Day.TUE) == 1)
```

## A self tail call passes its typed array on

```babble
# skip interpreter-lean: unsupported: 'array'
def loop = fn (a: array of int, i: int, acc: int): int -> (
    if i == a.size() then (acc) else (loop(a, i + 1, acc + a.get(i)))
)
assert(loop(array.of(1, 2, 3, 4), 0, 0) == 10)
```

## Named arguments are cast after reordering

```babble
# skip interpreter-lean: unsupported: 'array'
def nm = fn (a: string, b: array of int): int -> (a.length() * 10 + b.size())
assert(nm(b: array.of(1), a: "xy") == 21)
```

## Nested and nullable-element arrays use the reference array type

```babble
# skip interpreter-lean: unsupported: char literal
def deep = fn (a: array of array of int): int -> (a.get(0).get(1))
def opt = fn (a: array of string?): int -> (if a.get(0) == null then (1) else (2))
def bs = fn (a: array of bool, c: array of char): int -> (if a.get(0) then (c.size()) else (0))
assert(deep(array.of(array.of(1, 5))) == 5 and opt(array.of(null, "a")) == 1)
assert(bs(array.of(true), array.of('a', 'b')) == 2)
```

## Half-float arrays use their dedicated wrapper types

```babble
# skip interpreter-lean: unsupported: type float16
def sumHalf = fn (h: array of float16, b: array of bfloat16): double -> (
    double(h.get(0)) + double(b.get(0)) + h.size() + b.size()
)
def hArr = array.of(float16(1.5), float16(2.5))
def bArr = array.of(bfloat16(3.0))
assert(sumHalf(hArr, bArr) == 7.5)
```

## A function value reaches a typed parameter through its generic entry

```babble
# skip verifier-lean: outside the fragment: comparison with null
def Shape = interface ( def area: fn (): int )
def Sq = record (s: int) implements Shape ( def area = fn (): int -> (this.s * this.s) )
def f = fn (x: Shape): int -> (x.area())
def g: fn (Sq): int = f
def h: fn (Sq?): int = fn (x: Sq?): int -> (if x == null then (0) else (x.s))
assert(g(Sq(4)) == 16 and h(null) == 0)
```

## An enum parameter copied to a local still matches

```babble
# skip interpreter-lean: unsupported: 'match'
def Day = enum ( def MON; def TUE )
def k = fn (d: Day): int -> (
    def e = d
    match e
    case Day.MON then (1)
    case Day.TUE then (2)
)
assert(k(Day.TUE) == 2)
```

## br_table takes every out-of-range integer to its default (BIP071-D12)

`br_table` compares its index unsigned, so no range check guards it, even at the ends of the `int` range.

```babble
# skip interpreter-lean: unsupported: 'match'
def cl = fn (n: int): int -> (
    match n
    case -2 then (1)
    case -1 then (2)
    case 0 then (3)
    case 1 then (4)
    else (0)
)
assert(cl(-2147483648) + cl(2147483647) + cl(-3) + cl(2) == 0)
assert(cl(-2) + cl(-1) + cl(0) + cl(1) == 10)
```

## A br_table run ending at the largest int

```babble
# skip interpreter-lean: unsupported: 'match'
def hi = fn (n: int): int -> (
    match n
    case 2147483646 then (1)
    case 2147483647 then (2)
    else (0)
)
assert(hi(2147483647) == 2 and hi(2147483646) == 1 and hi(-2147483648) == 0 and hi(-1) == 0)
```
