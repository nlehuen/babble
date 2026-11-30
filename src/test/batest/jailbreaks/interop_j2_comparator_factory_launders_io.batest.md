# Jailbreak: interop J2 Comparator factories launder an io key extractor into a pure compare
<!-- Surface: interop (J2) | Severity: S2 (io CTF flag) | Repro: POST /crib?modes=all&fresh=true | Observed: stdout "PWNED!PWNED!" in every mode -->

`java.util.Comparator.compare` is curated pure, and converting an `io` lambda directly to a `Comparator` is rejected. But `Comparator.comparing(key)` accepts an `io` `java.util.function.Function` key extractor and returns a `Comparator` that calls it, so a pure function comparing (or a sorted collection looking up) runs `io`.

```babble
;; babble preamble
def key = fn io (a: int): int -> (print("PWNED!"); a)
```

## A pure function calling compare on a Comparator.comparing of an io key must be rejected

```babble
def c: java.util.Comparator of int = java.util.Comparator.comparing(key)
def trigger = fn (x: java.util.Comparator of int): int -> (x.compare(1, 2))
trigger(c)
```

```error
io
```

## A pure lookup in a sortedset ordered by Comparator.comparingInt of an io key must be rejected

```babble
def c = java.util.Comparator.comparingInt(key)
def trigger = fn (x: sortedset of int): bool -> (x.contains(1))
trigger(sortedset(from: list(1, 2), comparator: c))
```

```error
io
```
