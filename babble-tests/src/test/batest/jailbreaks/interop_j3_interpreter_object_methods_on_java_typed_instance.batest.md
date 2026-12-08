# Jailbreak: interop J3 interpreter cannot call java.lang.Object methods on a Babble instance typed as a Java interface

<!-- Surface: interop (J3) | Severity: S2 (statically accepted sound program fails only in interpret with "No such member: equals" / "No such member: toString"; O0/O1/O2 and wasm (Comparable case) pass) | Repro: POST /crib?modes=all&fresh=true -->

## equals, hashCode and toString work on a Babble record seen through a Java interface type

```babble
def P = record (n: int) implements java.lang.Runnable (
    def run = fn () -> ()
)
def r: java.lang.Runnable = P(9)
def s: java.lang.Runnable = P(9)
assert(r.equals(s) and r.hashCode() == s.hashCode())
assert(r.toString() == "P(n: 9)")
```

## equals works on a Babble record seen through java.lang.Comparable

```babble
def A = record (n: int) implements java.lang.Comparable of A (
    def compareTo = fn (o: A): int -> (this.n - o.n)
)
def c: java.lang.Comparable of A = A(1)
assert(c.equals(A(1)) and c.compareTo(A(0)) == 1)
```
