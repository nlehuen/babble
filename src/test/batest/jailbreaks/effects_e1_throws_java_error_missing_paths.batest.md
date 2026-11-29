# Jailbreak: effects E1 throwsJavaError missing across init, iterator, Java call, and callback
<!-- Surface: effects (E1) | Severity: S2 | Repro: POST /crib?modes=all&fresh=true -->

## parameterized init throwing java.lang.Error must not restore nothrow
```babble
def Boom = class () (
    init (x: int) -> (throw java.lang.Error("boom"))
)
def f = fn nothrow (): int -> (try (Boom(1); 0) catch e then (1))
try (println("RES:" + f()))
catch t: java.lang.Throwable then (println("ESCAPE:NOTHROW:" + t.getMessage()))
```
```error
nothrow
```

## babble iterator throwing java.lang.Error must not restore nothrow
```babble
def ErrIter = class () (
    def hasNext = fn (): bool -> (true)
    def next = fn (): int -> (throw java.lang.Error("boom"))
)
def f = fn nothrow (): int -> (try (for x in ErrIter() then (def _ = x); 0) catch e then (1))
try (println("RES:" + f()))
catch t: java.lang.Throwable then (println("ESCAPE:NOTHROW:" + t.getMessage()))
```
```error
nothrow
```

## java call throwing java.lang.Error must not restore nothrow
```babble
def BadCmp = class () implements java.lang.Comparable of BadCmp (
    def compareTo = fn (o: BadCmp): int -> (throw java.lang.Error("boom"))
)
def f = fn nothrow (): int -> (
    def c: java.lang.Comparable of BadCmp = BadCmp()
    try (c.compareTo(BadCmp()); 0) catch e then (1)
)
try (println("RES:" + f()))
catch t: java.lang.Throwable then (println("ESCAPE:NOTHROW:" + t.getMessage()))
```
```error
nothrow
```

## forwarded callback param throwing java.lang.Error must not restore nothrow
```babble
def apply = fn calling g (g: fn (): int): int -> (g())
def f = fn nothrow (h: fn (): int): int -> (try (apply(h)) catch e then (1))
try (println("RES:" + f(fn (): int -> (throw java.lang.Error("boom")))))
catch t: java.lang.Throwable then (println("ESCAPE:NOTHROW:" + t.getMessage()))
```
```error
nothrow
```
