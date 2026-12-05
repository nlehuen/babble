# Jailbreak: ownership O2 bound method ignores fn shared receiver and marks mut-receiver closures const shared
<!-- Surface: ownership (O2) | Severity: S2 (escalates to S0 at -O2) | Repro: POST /crib?modes=all&fresh=true -->

## Selecting bound fn shared method on mut shared receiver launders mut shared to const shared
```babble
def C = class (var v: int) (
    def share = fn shared (): shared C -> (this)
)
def c = C(1)
def s: mut shared C = c
def f = s.share
def fc: shared C = f()
s.v = 99
println("ESCAPE:" + fc.v)
```
```error
Cannot
```

## Selecting bound fn shared method on const borrowed parameter escapes borrowed receiver
```babble
def Box = class (var v: int) (
    def share = fn shared (): shared Box -> (this)
)
def leak = fn (b: Box): shared Box -> (
    def f = b.share
    f()
)
def u = Box(1)
def fb: shared Box = leak(u)
u.v = 99
println("ESCAPE:" + fb.v)
```
```error
Cannot
```

## Non-mut bound method on mut shared receiver gets const shared capability
```babble
def C = class (var v: int) (
    def get = fn (): int -> (this.v)
)
def c = C(1)
def s: mut shared C = c
def f: shared fn (): int = s.get
s.v = 99
println("ESCAPE:" + f())
```
```error
Cannot
```
