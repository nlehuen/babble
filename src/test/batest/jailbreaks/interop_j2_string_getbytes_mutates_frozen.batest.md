# Jailbreak: interop J2 String.getBytes(int, int, byte[], int) mutates frozen array of byte
<!-- Surface: interop (J2) | Severity: S2 | Repro: POST /crib?modes=all&fresh=true -->

## String.getBytes must require mut dst and reject frozen array of byte
```babble
def fr: frozen array of byte = freeze((array of byte).of(byte(0), byte(0), byte(0)))
def mutateFrozen = fn (b: frozen array of byte): byte -> (
    "ABC".getBytes(0, 3, b, 0)
    b.get(0)
)
def before = fr.get(0)
def after = mutateFrozen(fr)
println("" + before + " -> " + after)
```
```error
frozen
```
