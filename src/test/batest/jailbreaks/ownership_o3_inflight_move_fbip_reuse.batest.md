# Jailbreak: ownership O3 in-flight move bypasses BorrowLiveness and triggers FBIP reuse corruption
<!-- Surface: ownership (O3) / opt (R1) | Severity: S0 | Repro: POST /crib?modes=all&fresh=true -->

## Moving a unique list while it is an in-flight argument triggers S0 FBIP reuse corruption
```babble
def clash = fn (orig: list of int, copy: mut unique list of int): int -> (
    def a = orig.get(0)
    copy.set(0, 99)
    def b = orig.get(0)
    a * 1000 + b
)
def xs = list of int (1, 2)
println(clash(xs, list of int (from: move(xs))))
```
```error
borrowed
```
