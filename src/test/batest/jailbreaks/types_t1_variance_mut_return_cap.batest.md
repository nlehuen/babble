# Jailbreak: types T1 TypeVariance ignores returnCapability on read-only covariance

<!-- Surface: types (T1) | Severity: S1 (cast-free heap pollution / ClassCastException / Wasm illegal cast) | Repro: POST /crib?modes=all&fresh=true -->

## Class returning mut shared container of T must not be read-only covariant in T

```babble
def Holder of T = class (
    def getMut: fn volatile (): mut shared list of T
) (
    def leak = fn volatile (): mut shared list of T -> (this.getMut())
)
def corrupt = fn io (h: Holder of any) -> (
    def xs = h.leak()
    xs.add(42)
)
def ss: mut shared list of string = list of string ("ok")
def h = Holder of string (fn volatile (): mut shared list of string -> (ss))
corrupt(h)
println(ss.get(1).length())
```

```error
Type error
```
