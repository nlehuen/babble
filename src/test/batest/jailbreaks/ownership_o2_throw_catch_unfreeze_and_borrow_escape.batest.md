# Jailbreak: ownership O2 throw/catch unfreezes const shared and escapes borrowed values
<!-- Surface: ownership (O2) / opt (R1) | Severity: S0 | Repro: POST /crib?modes=all&fresh=true -->

## Throwing and catching a const shared Box unfreezes it and triggers S0 -O2 wrong code
```babble
def Box = class (var v: int) ()
def test = fn (fb: shared Box, m: mut shared Box): int -> (
    def a = fb.v
    m.v = 99
    def b = fb.v
    a * 1000 + b
)
def b = Box(1)
def fb: shared Box = freeze(move(b))
def m: mut shared Box = try (throw fb) catch e: Box then (e)
println(test(fb, m))
```
```error
Cannot
```

## Throwing and catching a const borrowed parameter escapes it as mut shared
```babble
def Box = class (var v: int) ()
def escape = fn (b: Box): mut shared Box -> (
    try (throw b) catch e: Box then (e)
)
def b = Box(1)
def fb: shared Box = freeze(move(b))
def m: mut shared Box = escape(fb)
m.v = 99
println("ESCAPE:" + fb.v)
```
```error
Cannot
```
