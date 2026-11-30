# Jailbreak: interop J2 a Stream pipeline's Iterator runs an io lambda under pure hasNext
<!-- Surface: interop (J2) | Severity: S2 (io CTF flag) | Repro: POST /crib?modes=all&fresh=true | Observed: stdout "PWNED!" in every JVM mode -->

`java.util.Iterator.hasNext` is curated pure. `Stream.map(f)` retains an `io` lambda; the pipeline's `iterator()` (an `io` call made where `io` is allowed) yields an `Iterator` whose `hasNext` pulls an element through `f`, so a pure function calling `hasNext` prints.

```babble
;; babble preamble
def key = fn io (a: int): int -> (print("PWNED!"); a)
```

## A pure hasNext on a Stream pipeline iterator must not run an io map lambda

```babble
def it = java.util.stream.Stream.of(1, 2).map(key).iterator()
def trigger = fn (x: java.util.Iterator of int): bool -> (x.hasNext())
trigger(it)
```

```error
io
```
