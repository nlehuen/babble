# Jailbreak: opt R5 caught ArrayStoreException leaks JVM-mangled class names only in compiled JVM modes

<!-- Surface: opt (R5) | Severity: S2 (O0/O1/O2 string(e) = "java.lang.ArrayStoreException: org.babblelang.generated.script_N.Square" / "[Lorg...Square;" while interpret, wasm-O1 and wasm-O2 report "Square" / "array of Square") | Repro: POST /crib?modes=all&fresh=true -->

## Storing a foreign Babble instance through a covariant any array reports the Babble class name in every mode

```babble
def Circle = class (def r: int) ()
def Square = class (def s: int) ()
def cs = array.of(Circle(3))
def anys: mut array of any = cs
def e = try (anys.set(0, Square(1)); "none") catch e then (string(e))
assert(e == "java.lang.ArrayStoreException: Square")
```

## Storing a foreign Babble array into a covariant nested array reports the Babble array type in every mode

```babble
def Circle = class (def r: int) ()
def Square = class (def s: int) ()
def mat = array.of((array of Circle?).of(Circle(1)))
def rows: mut array of (array of any?) = mat
def e = try (rows.set(0, (array of Square?).of(Square(2))); "none") catch e then (string(e))
assert(e == "java.lang.ArrayStoreException: array of Square")
```
