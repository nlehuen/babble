# Covariance of generic types

A `record of Cat` can stand for a `record of Animal`, and so can a class seen through a `borrowed`
reference, unless it gives out something in which the caller could store another `Animal`
(`BIP011-D8`, `BIP046-I1`).

```babble
# babble preamble
def Animal = interface (def n: fn (): int)
def Cat = record (c: int) implements Animal (def n = fn (): int -> (this.c))
def Dog = record (d: int) implements Animal (def n = fn (): int -> (this.d))
def cats: mut shared list of Cat = list(Cat(1))
```

## A borrowed source of objects stays covariant

```babble
# skip interpreter-lean: unsupported: 'list'
def Src of T = class (def get: fn volatile (): mut T)
def first = fn volatile (x: Src of Animal): int -> (x.get().n())
println(first(Src(fn volatile (): mut Cat -> (Cat(3)))))
```

```stdout
3
```

## A record stays covariant, and so does the interface it implements

```babble
# skip interpreter-lean: unsupported: 'list'
def Opt of T = sealed interface (def get: fn (): T)
def Some of T = record (v: T) implements Opt of T (def get = fn (): T -> (this.v))
def Pair of T = record (xs: list of T, ys: array of T)
def s: Some of Cat = Some(Cat(4))
def o: Opt of Animal = s
def p: Pair of Animal = Pair(list(Cat(5)), (array of Cat).of(Cat(6)))
println(o.get().n(), p.xs.get(0).n(), p.ys.at(0).n())
```

```stdout
456
```

## A borrowed object whose method returns a mutable value

The caller could add a `Dog` to the list it gets, so a `list of Cat` is no `list of Animal` here.

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a compile-time diagnostic
def Src of T = class (def get: fn volatile (): mut T)
def s: Src of (list of Cat) = Src(fn volatile (): mut list of Cat -> (cats))
def spoil = fn io (x: Src of (list of Animal)): void -> (x.get().add(Dog(2)))
spoil(s)
```

```diagnostic
error[E0306]: Type error: expected Src(borrowed list(shared Animal)), got Src(borrowed list(Cat))
  --> <input>:8:7
   |
 8 | spoil(s)
   |       ^
```

## A borrowed object that gives a mutable value to a callback

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a compile-time diagnostic
def Src of T = class (def each: fn io (fn io (mut T): void): void)
def s: Src of (list of Cat) = Src(fn io (cb: fn io (mut list of Cat): void): void -> (cb(cats)))
def spoil = fn io (x: Src of (list of Animal)): void -> (x.each(fn io (m: mut list of Animal): void -> (m.add(Dog(2)))))
spoil(s)
```

```diagnostic
error[E0306]: Type error: expected Src(borrowed list(shared Animal)), got Src(borrowed list(Cat))
  --> <input>:8:7
   |
 8 | spoil(s)
   |       ^
```

## The mutable value can be one object further

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a compile-time diagnostic
def Src of T = class (def get: fn volatile (): mut T)
def Outer of T = class (def src: Src of (list of T))
def o: Outer of Cat = Outer(Src(fn volatile (): mut list of Cat -> (cats)))
def spoil = fn io (x: Outer of Animal): void -> (x.src.get().add(Dog(2)))
spoil(o)
```

```diagnostic
error[E0201]: Type error: expected Outer(Animal), got Outer(Cat)
  --> <input>:9:7
   |
 9 | spoil(o)
   |       ^
```

## A mutable record gives out its mutable fields

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a compile-time diagnostic
def Pen of T = record (xs: mut shared list of T)
def p: mut shared Pen of Cat = Pen(cats)
def q: mut shared Pen of Animal = p
q.xs.add(Dog(2))
```

```diagnostic
error[E0201]: Type error: expected Pen(Animal), got Pen(Cat)
  --> <input>:7:35
   |
 7 | def q: mut shared Pen of Animal = p
   |        ------------------------ expected type declared here
   |                                   ^
```

## A mutable record can be written through its methods

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a compile-time diagnostic
def Pen of T = record (xs: mut shared list of T) (def add = fn mut (x: T): void -> (this.xs.add(x)))
def p: mut shared Pen of Cat = Pen(cats)
def spoil = fn io (x: mut Pen of Animal): void -> (x.add(Dog(2)))
spoil(p)
```

```diagnostic
error[E0201]: Type error: expected Pen(Animal), got Pen(Cat)
  --> <input>:8:7
   |
 8 | spoil(p)
   |       ^
```
