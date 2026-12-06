# Jailbreak: ownership O1/O2 try/catch supertype throw bypasses narrower catch capability join

<!-- Surface: ownership (O1/O2) | Severity: S2 (escapes mut borrowed & launders const borrowed to shared frozen) | Repro: POST /crib?modes=all&fresh=true -->

## Throwing supertype holding mut borrowed value must not escape via narrower catch

```babble
def Base = interface ()
def Box = class (var v: int) implements Base ()
var leaked: mut shared Box? = null
def steal = fn io (p: mut Box) -> (
    def a: mut Base = p
    try (
        if false then (throw Box(1)) else (throw a)
    ) catch e: Box then (
        leaked = e
    ) catch e then (())
)
def local = Box(10)
steal(local)
leaked!.v = 99
println(local.v)
```

```error
borrowed
```

## Throwing supertype holding const borrowed value must not launder into shared frozen global

```babble
def Base = interface ()
def Box = class (var v: int) implements Base ()
var frozenLeak: shared Box? = null
def stealFrozen = fn io (p: Box) -> (
    def a: Base = p
    try (
        if false then (throw freeze(Box(1))) else (throw a)
    ) catch e: Box then (
        frozenLeak = e
    ) catch e then (())
)
def m = Box(10)
stealFrozen(m)
m.v = 99
println(frozenLeak!.v)
```

```error
borrowed
```
