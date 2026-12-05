# Jailbreak: ownership O2 nested closures, local classes, and objects miss outer binding capabilities
<!-- Surface: ownership (O2) | Severity: S2 (escalates to S0 at -O2) | Repro: POST /crib?modes=all&fresh=true -->

## Nested closure capturing outer mut shared parameter gets const shared capability
```babble
def Box = class (var v: int) ()
def make = fn (m: mut shared Box): shared fn volatile (): int -> (
    def mid = fn (): shared fn volatile (): int -> (
        fn volatile (): int -> (m.v)
    )
    mid()
)
def b = Box(1)
def s: mut shared Box = b
def f: shared fn volatile (): int = make(s)
s.v = 99
println("ESCAPE:" + f())
```
```error
Cannot
```

## Local class capturing outer borrowed parameter escapes when constructed in nested helper
```babble
def Box = class (var v: int) ()
def leak = fn (b: Box): shared any -> (
    def View = class () (def read = fn (): int -> (b.v))
    def make = fn (): shared any -> (View())
    make()
)
def b = Box(42)
def escaped: shared any = leak(b)
println("ESCAPE:" + (escaped != null))
```
```error
Cannot
```

## Local class capturing outer mut shared parameter becomes const shared in nested helper
```babble
def Box = class (var v: int) ()
def Reader = interface (def read: fn (): int)
def leak = fn (m: mut shared Box): shared Reader -> (
    def View = class () implements Reader (def read = fn (): int -> (m.v))
    def make = fn (): shared Reader -> (View())
    make()
)
def b = Box(1)
def s: mut shared Box = b
def r: shared Reader = leak(s)
s.v = 99
println("ESCAPE:" + r.read())
```
```error
Cannot
```

## Local object capturing global mut shared binding gets const shared capability
```babble
def Box = class (var v: int) ()
def g: mut shared Box = Box(1)
def Reader = interface (def read: fn volatile (): int)
def make = fn (): shared Reader -> (
    object implements Reader (def read = fn volatile (): int -> (g.v))
)
def r: shared Reader = make()
g.v = 99
println("ESCAPE:" + r.read())
```
```error
Cannot
```
