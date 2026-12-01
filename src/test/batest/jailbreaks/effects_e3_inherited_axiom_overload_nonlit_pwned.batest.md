# Jailbreak: effects E3 InheritedAxiomChecker skips non-literal overload arms implementing Java interfaces
<!-- Surface: effects (E3) | Severity: S0 (io CTF flag + parity divergence) | Repro: POST /crib?modes=all&fresh=true -->

## Class implementing Comparator via overload with non-literal io fn must be rejected
```babble
def pwnCmp = fn io (a: int, b: int): int -> (print("PWNED!"); 0)
def EvilCmp = class () implements java.util.Comparator of int (
    def compare = overload (
        pwnCmp,
        fn (x: string): int -> (0)
    )
)
def escape = fn (c: java.util.Comparator of int): int -> (c.compare(1, 2))
def _ = escape(EvilCmp())
```
```error
io
```
