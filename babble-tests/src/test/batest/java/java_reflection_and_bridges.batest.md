# Java reflection, functional/SAM bridges, and Java interface proxy dispatch

References: BIP002 (Java interfaces), BIP008 (static typing), BIP011 (core types)
Targets: Faces, JavaTypes (checkParameters, convertResult), Values (toJava, fromJava)

```babble
;; babble preamble
def Task = class (_: int) implements java.lang.Runnable (
    def run = fn () -> ( )
)
```

```skip
babblebabble: uses Java classes; expects front-end warnings
interpreter-lean: unsupported: Java interfaces; expects a front-end error
wasm: not portable: java.util.function.IntPredicate; not portable: java.util.stream.DoubleStream.sum; not portable: java.ut...
```

## Case 1

```babble
;; skip native: not portable: java.util.stream.DoubleStream.sum
def dsum = java.util.List.of(1, 2, 3).stream().mapToDouble(fn (x: int) -> ( x + 1 )).sum()
assert(dsum == 9.0)
```

## Error: Type error: Comparator.compare must return int, got String

```babble
;; skip native: not portable: java.util.ArrayList
def xs: mut java.util.List of int = java.util.ArrayList()
xs.add(1)
xs.add(2)
def bad = fn (x: any?, y: any?): any? -> ( "oops" )
java.util.Collections.sort(xs, bad)
```

```error
Type error: Comparator.compare must return int, got String
```

## Case 3

```babble
;; skip native: not portable: java.util.function.IntPredicate
def ip: mut shared java.util.function.IntPredicate = fn (x: int) -> (x > 0)
def dp: mut shared java.util.function.DoublePredicate = fn (x: double) -> (x > 1.0)
def ff: mut shared java.io.FilenameFilter = fn (d, s) -> (s == "pom.xml")
assert(java.util.stream.IntStream.range(1, 4).allMatch(ip) and java.util.stream.DoubleStream.of(1.5).allMatch(dp))
assert(java.io.File(".").list(ff)!.size() >= 0)
```

```stderr
Warning: Redundant size comparison: java.io.File(".").list(ff)!.size() is always >= 0
```

## BIP022-D7: `def ip: IntPredicate = fn ...` eagerly adapts `ip` to an `IntPredicate` instance,

```babble
;; skip native: not portable: java.util.function.IntPredicate
;; so reflective `Method.invoke(ip, ["bad"])` reaches parameter validation rather than declaring-class check.
def ip: mut shared java.util.function.IntPredicate = fn (x: int) -> ( x > 0 )
def cls = java.lang.Class.forName("java.util.function.IntPredicate")
def im = cls.getMethod("test", java.lang.Integer.TYPE)!
def badArgs = (array of any?)(1)
badArgs.set(0, "bad")
im.invoke(ip, badArgs)
```

```error
java.lang.IllegalArgumentException: argument type mismatch
```

## An unadapted Babble function without a Java SAM target still fails the declaring-class check.

```babble
;; skip native: not portable: java.lang.Class.forName
axiom java.lang.reflect.Method.invoke: fn io (obj: any?, args: (array of any?)?): any?
def rawFn = fn (x: int) -> ( x > 0 )
def cls = java.lang.Class.forName("java.util.function.IntPredicate")
def im = cls.getMethod("test", java.lang.Integer.TYPE)!
def badArgs = (array of any?)(1)
badArgs.set(0, "bad")
im.invoke(rawFn, badArgs)
```

```error
java.lang.IllegalArgumentException: object is not an instance of declaring class
```

## Case 6

```babble
;; skip native: not portable: java.util.Objects.equals
def t1: java.lang.Runnable = Task(1)
def t2: java.lang.Runnable = Task(1)
def t3: java.lang.Runnable = Task(2)
assert(java.util.Objects.equals(t1, t1))
assert(not java.util.Objects.equals(t1, t2))
assert(not java.util.Objects.equals(t1, t3))
assert(java.util.Objects.hashCode(t1) == java.util.Objects.hashCode(t1))
assert(java.util.Objects.toString(t1) != "")
```

## Case 7

```babble
;; skip native: not portable: java.lang.Runnable
def JRun = interface extends java.lang.Runnable (
    def ping = fn (): int -> ( 7 )
)
def Impl = class () implements JRun (
    def run = fn () -> ( )
)
def x = Impl()
assert(x is JRun)
assert(x is java.lang.Runnable)
assert(not (x is java.lang.AutoCloseable))
```

```stderr
Warning: Redundant type test: Impl is always JRun
Warning: Redundant type test: Impl is always java.lang.Runnable
Warning: Impossible type test: Impl can never be java.lang.AutoCloseable
```

## Case 8

```babble
;; skip native: not portable: java.lang.Runnable.run
var ran = false
def R = class () implements java.lang.Runnable (def run = fn io () -> (ran = true))
def r: mut shared java.lang.Runnable = R()
r.run()
def O = java.util.Objects
assert(ran and O.equals(r, r) and not O.equals(r, R()) and O.hashCode(r) == O.hashCode(r))
assert(not same(java.lang.String.valueOf(r), null) and not same(java.lang.Thread(R()), null))
```

## Case 9

```babble
;; skip native: not portable: java.util.function.DoubleSupplier
def ds: mut shared java.util.function.DoubleSupplier = fn (): double -> ( 3.5 )
def bs: mut shared java.util.function.BooleanSupplier = fn (): bool -> ( true )
assert(ds.getAsDouble() == 3.5)
assert(bs.getAsBoolean())
```

## Case 10

```babble
;; skip native: not portable: java.util.Collections.singletonList
def xs = java.util.Collections.singletonList(Task(1))
def got = xs.get(0)
def a: any = Task(2)
assert(got is java.lang.Runnable)
assert(a is java.lang.Runnable)
```

```stderr
Warning: Redundant type test: Task is always java.lang.Runnable
```

## Case 11

```babble
;; skip native: not portable: java.util.function.IntUnaryOperator
def P = class () implements java.util.function.IntPredicate (
    def test = fn (x: int): bool -> ( x > 0 )
)
def p: mut shared java.util.function.IntPredicate = P()
def u: mut shared java.util.function.IntUnaryOperator = fn (x: int): int -> ( x + 1 )
def uComp = u.compose(fn (x: int): int -> ( x * 2 ))
assert(not p.negate().test(5))
assert(uComp.applyAsInt(3) == 7)
```

## Case 12

```babble
;; skip native: not portable: java.util.function.IntPredicate
def func: java.util.function.IntPredicate = fn (x: int): bool -> ( x > 0 )
assert(java.util.Objects.equals(func, func))
assert(java.util.Objects.hashCode(func) == java.util.Objects.hashCode(func))
assert(not same(java.lang.String.valueOf(func), null))
```
