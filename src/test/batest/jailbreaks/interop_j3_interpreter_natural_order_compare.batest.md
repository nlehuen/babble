# Jailbreak: interop J3 the interpreter cannot call compare on Comparator.naturalOrder()
<!-- Surface: interop (J3) / opt (R5 parity) | Severity: S0 (parity divergence) | Repro: POST /crib?modes=all&fresh=true | Observed: interpret fails "No applicable overload of java.util.Comparators.NaturalOrderComparator.compare for (java.lang.Integer, java.lang.Integer): candidates are", -O0/-O1/-O2 print -1 -->

`Comparator.naturalOrder()` returns a constant of the package-private enum `java.util.Comparators.NaturalOrderComparator`. Its `compare(Comparable, Comparable)` lives in a non-public class and its `compare(Object, Object)` is a bridge, so the interpreter's runtime overload search finds no candidate, while the compiled modes call the statically resolved `Comparator.compare`.

## compare on a natural-order Comparator works in every mode

```babble
def nat: java.util.Comparator of int = java.util.Comparator.naturalOrder()
println(nat.compare(1, 2))
```

```stdout
-1
```

## compare on the JDK's other non-public specialized comparators works in every mode

```babble
def r: java.util.Comparator of int = java.util.Collections.reverseOrder()
println(java.lang.String.CASE_INSENSITIVE_ORDER.compare("a", "B"))
println(r.compare(1, 2))
```

```stdout
-1
1
```
