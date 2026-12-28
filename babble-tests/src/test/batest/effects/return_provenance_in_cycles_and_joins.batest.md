# Return provenance through recursive components and parallel joins

References: `BIP070-D7` (a recursive component starts its return provenance optimistic, like its effects), `BIP070-D8` (a `parallel` branch result keeps the heap nodes it had inside the branch), `BIP043-D7` (scoped borrows), `BIP052` (call contracts).

A fresh list stays fresh when it comes back through a mutually recursive call or a `parallel` branch, so mutating it keeps `threadsafe` or pure. A list that is really shared, such as a module-level one, is still rejected.

```skip
interpreter-lean: unsupported: 'list'
```

## Mutual recursion keeps a fresh io threadsafe result local

```babble
def leaf = fn io threadsafe (n: int): mut list of int -> (
    if n > 0 then (return grow(n - 1))
    println("bottom")
    list of int ()
)
def grow = fn io threadsafe (n: int): mut list of int -> (
    def xs = leaf(n)
    xs.add(n)
    xs
)
assert(grow(3).size() == 4)
```

```stdout
bottom
```

## Three-function cycle keeps a fresh io threadsafe result local

```babble
def a = fn io threadsafe (n: int): mut list of int -> (
    if n > 0 then (return b(n - 1))
    println("bottom")
    list of int ()
)
def b = fn io threadsafe (n: int): mut list of int -> (
    def xs = c(n)
    xs.add(n)
    xs
)
def c = fn io threadsafe (n: int): mut list of int -> ( def ys = a(n); ys.add(-n); ys )
assert(b(4).size() == 10)
```

```stdout
bottom
```

## A constructor inside a recursive component keeps its own summary

```babble
def Node = class (def depth: int) (
    init io (n: int, step: int) -> ( this(count(n) * step) )
)
def count = fn io threadsafe (n: int): int -> (
    if n > 0 then (Node(n - 1, 1).depth + 1) else (println("bottom"); 0)
)
assert(count(3) == 3)
```

```stdout
bottom
```

## An axiom partner keeps its declared contract, which promises no fresh result

```babble
# skip babblebabble: accepts an invalid program
def leaf = fn axiom threadsafe (n: int): mut list of int -> (
    if n > 0 then (return grow(n - 1))
    list of int ()
)
def grow = fn io threadsafe (n: int): mut list of int -> (
    def xs = leaf(n)
    xs.add(n)
    println(xs.size())
    xs
)
grow(3)
```

```diagnostic
error[E0201]: Function grow declared threadsafe violates threadsafe guarantee
  --> <input>:5:12
   |
 5 | | def grow = fn io threadsafe (n: int): mut list of int -> (
 6 | |     def xs = leaf(n)
 7 | |     xs.add(n)
 8 | |     println(xs.size())
 9 | |     xs
10 | | )
   | |^
```

## Mutual recursion still rejects mutating a module-level list

```babble
# skip babblebabble: accepts an invalid program
def cache = list of int ()
def leaf = fn io threadsafe (n: int): mut list of int -> (
    if n > 0 then (return grow(n - 1))
    println("bottom")
    cache
)
def grow = fn io threadsafe (n: int): mut list of int -> (
    def xs = leaf(n)
    xs.add(n)
    xs
)
grow(3)
```

```diagnostic
error[E0201]: Function leaf declared threadsafe violates threadsafe guarantee
  --> <input>:2:12
   |
 2 | | def leaf = fn io threadsafe (n: int): mut list of int -> (
 3 | |     if n > 0 then (return grow(n - 1))
 4 | |     println("bottom")
 5 | |     cache
 6 | | )
   | |^

error[E0201]: Function grow declared threadsafe violates threadsafe guarantee
  --> <input>:7:12
   |
 7 | | def grow = fn io threadsafe (n: int): mut list of int -> (
 8 | |     def xs = leaf(n)
 9 | |     xs.add(n)
10 | |     xs
11 | | )
   | |^
```

## Pure mutual recursion still rejects mutating a module-level list

```babble
# skip babblebabble: reports a different diagnostic
def cache = list of int ()
def leaf = fn (n: int): mut list of int -> (
    if n > 0 then (return grow(n - 1))
    cache
)
def grow = fn (n: int): mut list of int -> (
    def xs = leaf(n)
    xs.add(n)
    xs
)
grow(3)
```

```diagnostic
error[E0301]: Function leaf violates pure guarantee (performs I/O or external mutation): mark function as io
  --> <input>:2:12
   |
 2 | | def leaf = fn (n: int): mut list of int -> (
 3 | |     if n > 0 then (return grow(n - 1))
 4 | |     cache
 5 | | )
   | |^

error[E0301]: Function grow violates pure guarantee (performs I/O or external mutation): mark function as io
  --> <input>:6:12
   |
 6 | | def grow = fn (n: int): mut list of int -> (
 7 | |     def xs = leaf(n)
 8 | |     xs.add(n)
 9 | |     xs
10 | | )
   | |^

error[E0301]: Cannot mutate external object in pure function (mut Java method xs.add): mark function as io
  --> <input>:8:5
   |
 8 |     xs.add(n)
   |     ^^^^^^^^^
```

## Pure join block mutates a fresh branch result

```babble
def leaf = fn (): mut list of int -> ( list of int () )
def both = fn (): mut list of int -> (
    parallel (
        def a = leaf()
        def b = leaf()
    ) then (
        a.add(b.size())
        a
    )
)
assert(both().size() == 1)
```

## A statement branch beside a fresh result leaves the result fresh

```babble
def leaf = fn (): mut list of int -> ( list of int () )
def checked = fn (n: int): int -> (
    parallel (
        def a = leaf()
        assert(n >= 0, "negative")
    ) then (
        a.add(n)
        a.size()
    )
)
assert(checked(2) == 1)
```

## Pure join block in a loop mutates each iteration's fresh results

```babble
def mk = fn (n: int): mut list of int -> ( def l = list of int (); l.add(n); l )
def total = fn (): int -> (
    var sum = 0
    for i in 0..<3 do (
        parallel (
            def a = mk(i)
            def b = mk(i + 1)
        ) then (
            a.add(b.get(0))
            sum += a.size()
        )
    )
    sum
)
assert(total() == 6)
```

## Join block mutates a result a branch built in its own loop

```babble
def rows = fn io threadsafe (n: int): int -> (
    parallel (
        def a = (def l = list of list of int (); for _ in 0..<n do (l.add(list of int ())); l)
        def b = n
    ) then (
        a.add(list of int ())
        println(a.size())
        a.size() + b
    )
)
assert(rows(3) == 7)
```

```stdout
4
```

## Loop moves a fresh unique list into a branch and mutates it in the join

```babble
def mk = fn (n: int): mut unique list of int -> ( def l = list of int (); l.add(n); l )
def total = fn (): int -> (
    var sum = 0
    for i in 0..<3 do (
        def x = mk(i)
        parallel (
            def a = move(x)
            def b = mk(i)
        ) then (
            a.add(b.size())
            sum += a.size()
        )
    )
    sum
)
assert(total() == 6)
```

## Pure join block still rejects mutating a module-level list from a branch

```babble
# skip babblebabble: reports a different diagnostic
def cache = list of int ()
def fetch = fn io (): mut list of int -> ( println("fetch"); cache )
def both = fn (): int -> (
    parallel (
        def a = fetch()
        def b = 1
    ) then (
        a.add(b)
        a.size()
    )
)
both()
```

```diagnostic
error[E0301]: Function both violates pure guarantee (performs I/O or external mutation): mark function as io
  --> <input>:3:12
   |
 3 | | def both = fn (): int -> (
 4 | |     parallel (
   | ...
10 | |     )
11 | | )
   | |^

error[E0201]: Parallel branch must be threadsafe: captures non-threadsafe callable 'fetch'
  --> <input>:5:17
   |
 5 |         def a = fetch()
   |                 ^^^^^^^

error[E0301]: Cannot mutate external object in pure function (mut Java method a.add): mark function as io
  --> <input>:8:9
   |
 8 |         a.add(b)
   |         ^^^^^^^^
```

## Join block still rejects mutating a borrowed parameter returned by a branch

```babble
# skip babblebabble: reports a different diagnostic
def both = fn (xs: list of int): int -> (
    parallel (
        def a = xs
        def b = 1
    ) then (
        a.add(b)
        a.size()
    )
)
both(list of int ())
```

```diagnostic
error[E0306]: Cannot return scoped-borrowed outer variable 'xs' from parallel branch: use move(xs) or freeze(...)
  --> <input>:3:17
   |
 3 |         def a = xs
   |                 ^^

error[E0306]: Cannot call mut method add on const borrowed value
  --> <input>:6:9
   |
 6 |         a.add(b)
   |         ^^^^^^^^
```
