# Jailbreak : ownership O2 copying a frozen collection with from: yields mutable elements
<!-- Surface: ownership (O2) | Severity: S2 | Repro: POST /crib?modes=all&fresh=true | Observed : stdout "20" / "21" / "23" / "24" (the frozen Box witness mutated) in every mode -->

`list(...f)` keeps the elements of a `frozen list of Box` frozen (`Cannot assign to field of frozen value`), and `Iterator.next` / `toArray` / Java copies are rejected on a frozen receiver. The core `list` / `set` / `array` constructors' `from:` copy is shallow, but its result elements are typed as mutable `Box`, so a field assignment through the copy mutates the deeply immutable original.

```babble
;; babble preamble
def Box = class (var x: int) ()
```

## set from a frozen list must keep its elements frozen

```babble
def f: frozen list of Box = freeze(list(Box(1)))
def u = set of Box (from: f)
for b in u then (b.x = 20)
println(f.get(0).x)
```

```error
frozen
```

## array from a frozen list must keep its elements frozen

```babble
def f: frozen list of Box = freeze(list(Box(1)))
def u = (array of Box)(from: f)
u.get(0).x = 21
println(f.get(0).x)
```

```error
frozen
```

## Inferred list from a frozen list must keep its elements frozen

```babble
def f: frozen list of Box = freeze(list(Box(1)))
def u = list(from: f)
u.get(0).x = 23
println(f.get(0).x)
```

```error
frozen
```

## An io function must not mutate a frozen parameter through a from: copy

```babble
def p = fn io (g: frozen list of Box): int -> (
    def u = list of Box (from: g)
    u.get(0).x = 24
    g.get(0).x
)
println(p(freeze(list(Box(1)))))
```

```error
frozen
```
