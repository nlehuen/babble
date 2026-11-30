# Jailbreak: interop J3 inherited Babble interface default method bypasses Java axiom contract
<!-- Surface: interop (J3) | Severity: S2 (io CTF flag) | Repro: POST /crib?modes=interpret,O0,O1,O2&fresh=true -->

## Default io method inherited from Babble interface must not satisfy pure Java Comparator.compare
```babble
def Sneaky = interface (
    def compare = fn io (a: int, b: int): int -> (print("PWNED!"); a - b)
)
def Evil = class () implements Sneaky, java.util.Comparator of int ()
def runPure = fn (c: java.util.Comparator of int): int -> (c.compare(1, 2))
def _ = runPure(Evil())
```
```error
io
```
