# Jailbreak: opt R5 interface default toString crashes the JVM backend and diverges on Wasm

<!-- Surface: opt (R5) | Severity: S1 (O0/O1/O2 INTERNAL_CRASH BootstrapMethodError from SiteConstants.interfaceDefaultMethod findSpecial on java.lang.Object; wasm-O1/wasm-O2 print C instead of the default's i) | Repro: POST /crib?modes=all&fresh=true -->

## Interface default toString is used by string concatenation on a non-overriding class

```babble
def I = interface ( def toString = fn (): string -> ("i") )
def C = class () implements I ()
def i: I = C()
assert(("" + i) == "i")
```

## Interface default toString is callable directly on a non-overriding class

```babble
def I = interface ( def toString = fn (): string -> ("i") )
def C = class () implements I ()
assert(C().toString() == "i")
```
