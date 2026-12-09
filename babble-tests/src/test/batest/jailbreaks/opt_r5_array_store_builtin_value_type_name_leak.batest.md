# Jailbreak: opt R5 ArrayStoreException of a built-in value leaks JVM class names on the JVM

<!-- Surface: opt (R5) | Severity: S2 (interpret, O0, O1 and O2 string(e) = "java.lang.ArrayStoreException: [I" / "...: org.babblelang.runtime.jvm.IntRange" / "...: java.lang.Integer" while wasm-O1 and wasm-O2 report "array of int" / "range" / "int") | Repro: POST /crib?modes=all&fresh=true -->

Round 28 made a covariant array store of a foreign Babble class or Babble class array report the
Babble type name in every mode (`backend_value_parity`). Storing a built-in value (an `array of
int`, a `range`, a boxed `int`) through the same covariant `array of any` still reports the JVM
class name in every JVM mode, while Wasm reports the Babble type name. These cases assert the
Babble name, as the round-28 fix did for Babble classes.

## Storing an array of int through a covariant any array reports array of int in every mode

```babble
def strs = array.of("a", "b")
def anys: mut array of any = strs
def e = try (anys.set(0, array.of(1)); "none") catch e then (string(e))
assert(e == "java.lang.ArrayStoreException: array of int")
```

## Storing a range through a covariant any array reports range in every mode

```babble
def strs = array.of("a", "b")
def anys: mut array of any = strs
def e = try (anys.set(0, 0..<2); "none") catch e then (string(e))
assert(e == "java.lang.ArrayStoreException: range")
```
