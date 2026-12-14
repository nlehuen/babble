# Cached LambdaMetafactory SAM adapters, FLAG_BRIDGES, primitive conversions, and Proxy fallbacks

References: BIP002 §13, RM003 (proxy-free Java SAM adapters), Faces

```babble
;; babble preamble
def Demo = import("org.babblelang.tests").JavaClassDemo
```

```skip
babblebabble: uses Java classes; uses Babble's own Java classes; expects a front-end error
interpreter-lean: stuck: No such name: import; expects a front-end error; unsupported: Java interfaces
wasm, native: not portable: Java package import: org.babblelang.tests
```

## Case 1

```babble
var log = ""
def r1 = java.lang.Runnable(fn () -> ( log += "a" ))
def r2 = java.lang.Runnable(fn () -> ( log += "b" ))
r1.run()
r2.run()
assert(log == "ab")
assert(not Demo.isProxy(r1))
assert(r1.getClass() == r2.getClass())
```

## Case 2

```babble
def IntOp = java.util.function.IntUnaryOperator
def f1 = IntOp(fn (x: int): int -> ( x + 2 ))
def f2 = IntOp(fn (x: int): int -> ( x * 3 ))
def cmp = java.util.Comparator(fn (a: int, b: int): int -> ( a - b ))
assert(not Demo.isProxy(f1))
assert(f1.getClass() == f2.getClass())
assert(f1.andThen(f2).applyAsInt(4) == 18)
assert(cmp.reversed().compare(2, 5) > 0)
```

## Generic SAM with erased Predicate superinterface bridge (altMetafactory FLAG_BRIDGES)

```babble
def sc = Demo.StringCriterion(fn (s: string): bool -> ( s == "ok!" or s == "ok?" ))
assert(not Demo.isProxy(sc))
assert(sc.test("ok!"))
assert(not sc.negate().test("ok!"))
assert(Demo.invokeErasedPredicate(sc, "ok?"))
assert(not Demo.invokeErasedPredicate(sc, "no"))
```

## Case 4

```babble
def cs = Demo.CovariantSupplier(fn (): string -> ( "bridged" ))
assert(not Demo.isProxy(cs))
assert(cs.get() == "bridged")
assert(Demo.invokeErasedSupplier(cs) == "bridged")
```

## Case 5

```babble
def nine = java.lang.Character.forDigit(9, 10)
def ch = Demo.CharSupplier(fn volatile (): any? -> ( nine ))
def by = Demo.ByteUnary(fn (b: any?): any? -> ( b ))
assert(not Demo.isProxy(ch))
assert(ch.getAsChar() == nine)
assert(by.apply(java.lang.Byte.valueOf("3")) == 3)
```

## Case 6

```babble
def sh = Demo.ShortUnary(fn io (s: any?): any? -> ( java.lang.Byte.valueOf("7") ))
def fl = Demo.FloatUnary(fn (f: any?): any? -> ( 5 ))
def lg = java.util.function.IntToLongFunction(fn (n: int): any? -> ( n + 10 ))
assert(sh.apply(java.lang.Short.valueOf("1")) == 7)
assert(fl.apply(java.lang.Float.parseFloat("1.5")) == 5.0)
assert(lg.applyAsLong(5) == 15)
```

## Case 7

```babble
def Adder = class (def base: int) (
    def add = fn (x: int): int -> ( this.base + x )
)
def boundOp = java.util.function.IntUnaryOperator(Adder(100).add)
assert(not Demo.isProxy(boundOp))
assert(boundOp.applyAsInt(23) == 123)
```

## Case 8

```babble
def Pair = record (a: int, b: int) ()
def mk: mut shared java.util.function.BiFunction of (int, int, Pair) = java.util.function.BiFunction(Pair)
assert(not Demo.isProxy(mk))
assert(mk.apply(3, 4) == Pair(3, 4))
def nested = java.util.function.Supplier(fn (): mut shared java.lang.Runnable -> ( java.lang.Runnable(fn () -> ()) ))
assert(not Demo.isProxy(nested.get()))
```

## Arity 8 dispatches through SamInvoker.invoke8

`Faces` looks each `SamInvoker.invoke<arity>` up by name (`"invoke" + arity`). The JDK's own SAMs stop at arity 3 or so, so one fixture SAM per arity from 8 to 15 reaches the invokers no other case does.

```babble
def s = Demo.Arity8Sam(fn (a: int, b: int, c: int, d: int, e: int, f: int, g: int, h: int): int -> ( a * 100 + h ))
assert(not Demo.isProxy(s))
assert(s.apply(1, 2, 3, 4, 5, 6, 7, 8) == 108)
```

## Arity 9 dispatches through SamInvoker.invoke9

```babble
def s = Demo.Arity9Sam(fn (a: int, b: int, c: int, d: int, e: int, f: int, g: int, h: int, i: int): int -> ( a * 100 + i ))
assert(not Demo.isProxy(s))
assert(s.apply(1, 2, 3, 4, 5, 6, 7, 8, 9) == 109)
```

## Arity 10 dispatches through SamInvoker.invoke10

```babble
def s = Demo.Arity10Sam(fn (a: int, b: int, c: int, d: int, e: int, f: int, g: int, h: int, i: int, j: int): int -> ( a * 100 + j ))
assert(not Demo.isProxy(s))
assert(s.apply(1, 2, 3, 4, 5, 6, 7, 8, 9, 10) == 110)
```

## Arity 11 dispatches through SamInvoker.invoke11

```babble
def s = Demo.Arity11Sam(fn (a: int, b: int, c: int, d: int, e: int, f: int, g: int, h: int, i: int, j: int, k: int): int -> ( a * 100 + k ))
assert(not Demo.isProxy(s))
assert(s.apply(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11) == 111)
```

## Arity 12 dispatches through SamInvoker.invoke12

```babble
def s = Demo.Arity12Sam(fn (a: int, b: int, c: int, d: int, e: int, f: int, g: int, h: int, i: int, j: int, k: int, l: int): int -> ( a * 100 + l ))
assert(not Demo.isProxy(s))
assert(s.apply(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12) == 112)
```

## Arity 13 dispatches through SamInvoker.invoke13

```babble
def s = Demo.Arity13Sam(fn (a: int, b: int, c: int, d: int, e: int, f: int, g: int, h: int, i: int, j: int, k: int, l: int, m: int): int -> ( a * 100 + m ))
assert(not Demo.isProxy(s))
assert(s.apply(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13) == 113)
```

## Arity 14 dispatches through SamInvoker.invoke14

```babble
def s = Demo.Arity14Sam(fn (a: int, b: int, c: int, d: int, e: int, f: int, g: int, h: int, i: int, j: int, k: int, l: int, m: int, n: int): int -> ( a * 100 + n ))
assert(not Demo.isProxy(s))
assert(s.apply(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14) == 114)
```

## Arity 15 dispatches through SamInvoker.invoke15

```babble
def s = Demo.Arity15Sam(fn (a: int, b: int, c: int, d: int, e: int, f: int, g: int, h: int, i: int, j: int, k: int, l: int, m: int, n: int, o: int): int -> ( a * 100 + o ))
assert(not Demo.isProxy(s))
assert(s.apply(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15) == 115)
```

## Arity 16 is the maximum handled by LambdaMetafactory

```babble
def s16 = Demo.Arity16Sam(fn (
    a: int, b: int, c: int, d: int, e: int, f: int, g: int, h: int,
    i: int, j: int, k: int, l: int, m: int, n: int, o: int, p: int
): int -> ( a + b + c + d + e + f + g + h + i + j + k + l + m + n + o + p ))
assert(not Demo.isProxy(s16))
assert(s16.apply(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16) == 136)
```

## Arity > 16 falls back from LambdaMetafactory to Proxy

```babble
def s17 = Demo.Arity17Sam(fn (
    a: int, b: double, c: java.io.File, d: string, e: int, f: int, g: int, h: int,
    i: int, j: int, k: int, l: int, m: int, n: int, o: int, p: int, q: int
): double -> ( a + b + (if d == "abcd" then ( 4 ) else ( 0 )) + q ))
assert(Demo.isProxy(s17))
assert(s17.apply(2, 1.5, java.io.File("."), "abcd", 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 10) == 17.5)
```

## Case 11

```babble
def s17 = Demo.Arity17Sam(fn (
    a: int, b: double, c: java.io.File, d: string, e: int, f: int, g: int, h: int,
    i: int, j: int, k: int, l: int, m: int, n: int, o: int, p: int, q: int
): double -> ( 0.0 ))
def obj: any = s17
assert(s17.tag() == 17)
assert(java.util.Objects.toString(obj) == "function as Arity17Sam")
```

## Package-private SAM falls back from LambdaMetafactory to Proxy

```babble
assert(Demo.invokeHiddenSam(fn (x: int): int -> ( x * 3 ), 7) == 21)
```

## Error: Type error: expected int, got null

```babble
def op = Demo.BoxedIntUnaryOperator(fn (x: int): int -> ( x + 1 ))
assert(not Demo.isProxy(op))
Demo.invokeUnaryBoxed(op, Demo.boxedInt(false))
```

```error
Type error: expected int, got null
```

## Error: Type error: IntUnaryOperator.applyAsInt must return int, got String

```babble
def bad = java.util.function.IntUnaryOperator(fn (x: int): any? -> ( "wrong" ))
bad.applyAsInt(1)
```

```error
Type error: IntUnaryOperator.applyAsInt must return int, got String
```

## Error: StringCriterion.test takes 1 arguments, function takes 2

```babble
Demo.StringCriterion(fn (a: string, b: string): bool -> ( a == b ))
```

```error
StringCriterion.test takes 1 arguments, function takes 2
```

## SAM lambdas passed to Optional.map, List.removeIf, and List.sort

```babble
def mapped = java.util.Optional.of(6).map(fn (x: int): int -> ( x * x )).get()
assert(mapped == 36)

def xs: mut java.util.List of int = java.util.ArrayList()
xs.add(3)
xs.add(1)
xs.add(4)
xs.add(2)
xs.removeIf(fn (x) -> ( x > 2 ))
xs.sort(fn (a, b) -> ( a - b ))
assert(xs.toString() == "[1, 2]")
```

## Babble class implementing Java Supplier interface

```babble
def Greeter = class (def tag: string) implements java.util.function.Supplier of string (
    def get = fn (): string -> ( "sup:" + this.tag )
)
def sup: mut shared java.util.function.Supplier of string = Greeter("ok")
assert(sup.get() == "sup:ok")
```

## IO SAM Comparator lambda passed to Collections.sort

```babble
def names: mut java.util.List of string = java.util.ArrayList()
names.add("pear")
names.add("fig")
names.add("apple")
java.util.Collections.sort(names, fn io (a: string, b: string): int -> (
    def la = java.lang.StringBuilder(a).length()
    def lb = java.lang.StringBuilder(b).length()
    la - lb
))
assert(names.toString() == "[fig, pear, apple]")
```
