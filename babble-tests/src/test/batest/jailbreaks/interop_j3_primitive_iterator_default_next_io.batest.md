# Jailbreak: interop J3 PrimitiveIterator.OfInt default next runs an io nextInt under the pure Iterator.next contract

<!-- Surface: interop (J3) | Severity: S2 (a pure function calling Iterator.next prints PWNED! through the inherited Java default next -> nextInt, interpret/O0/O1/O2) | Repro: POST /crib?modes=all&fresh=true -->

## An io nextInt behind the inherited default Iterator.next is rejected

```babble
def I = class () implements java.util.PrimitiveIterator.OfInt (
    def hasNext = fn (): bool -> (true)
    def nextInt = fn io (): int -> (print("PWNED!"); 1)
)
def p = fn (it: mut java.util.Iterator of java.lang.Integer): int -> (it.next())
println(p(I()))
```

```error
Function nextInt violates hermetic guarantee of axiom java.util.Iterator.next
```
