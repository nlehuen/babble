# Jailbreak: interop J3 interpreter passes raw instances inside Babble arrays to Java, losing Java interface bridges

<!-- Surface: interop (J3) | Severity: S2 (sound program crashes only in interpret: ClassCastException InterpretedInstance cannot be cast to java.lang.Comparable; O0/O1/O2 pass) | Repro: POST /crib?modes=all&fresh=true -->

## Java Arrays.sort and binarySearch call a Babble record's compareTo through an array in every mode

```babble
def A = record (n: int) implements java.lang.Comparable of A (
    def compareTo = fn (o: A): int -> (this.n - o.n)
)
def f = fn io (): string -> (
    def arr = array.of(A(5), A(1))
    java.util.Arrays.sort(arr)
    "" + arr.get(0) + java.util.Arrays.binarySearch(arr, A(5))
)
assert(f() == "A(n: 1)1")
```
