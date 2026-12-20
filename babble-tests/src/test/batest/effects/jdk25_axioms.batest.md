# JDK 25 curated Java axioms (`java.lang.IO`, `java.lang.foreign`, `Gatherer`/`Gatherers`)

References: `BIP074` (`java/lang/curated.ba`, `java/lang/foreign/curated.ba`, `java/util/stream/curated.ba`).

```skip
babblebabble: expects a front-end error; uses Java classes
interpreter-lean: expects a front-end error; stuck: No such name: java
```

## `java.lang.IO.println` is rejected in a pure function

```babble
def bad = fn (): void -> (java.lang.IO.println("hi"))
```

```error
Function bad violates pure guarantee (performs I/O or external mutation): mark function as io
```

## `java.lang.IO.readln` returns nullable `string?`

```babble
def bad = fn io (): string -> (java.lang.IO.readln())
```

```error
Type error: expected string, got string?
```

## `java.lang.foreign.Arena.ofConfined` is rejected in a pure function

```babble
def bad = fn (): java.lang.foreign.Arena -> (java.lang.foreign.Arena.ofConfined())
```

```error
Function bad violates pure guarantee (performs I/O or external mutation): mark function as io
```

## `java.lang.foreign` off-heap `Arena` and `MemorySegment` round-trip

```babble
# skip wasm: not portable: Java package import: java.lang.foreign
def f = import("java.lang.foreign")
def run = fn io (): int -> (
    def arena: mut shared f.Arena = f.Arena.ofConfined()
    try (
        def seg: mut shared f.MemorySegment = arena.allocate(4L, 4L)
        seg.set(f.ValueLayout.JAVA_INT, 0L, 42)
        seg.get(f.ValueLayout.JAVA_INT, 0L)
    ) finally (
        arena.close()
    )
)
assert(run() == 42)
```

## `Stream.gather` rejects a `Gatherer` retaining an `io` callback

```babble
def g = java.util.stream.Gatherers.scan(
    fn (): int -> (0),
    fn io (acc: int, x: int): int -> (print("PWNED!"); acc + x)
)
def xs = java.util.List.of(1).stream().gather(g).toList()
```

```error
Callback kept by java.util.stream.Stream.gather violates pure guarantee of axiom java.lang.Iterable.iterator
```
