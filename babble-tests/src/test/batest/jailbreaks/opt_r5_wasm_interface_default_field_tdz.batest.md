# Jailbreak: opt R5 Wasm interface default method reads an uninitialized value member without TDZ check

<!-- Surface: opt (R5) | Severity: S1 (wasm-O1/wasm-O2 read 0 / leak the undefined sentinel as "<object>" into a string where interpret/O0/O1/O2 throw Member used before definition) | Repro: POST /crib?modes=all&fresh=true -->

## Interface default reading a primitive member before its definition throws on every backend

```babble
def HasX = interface (
    def x: int
    def twice = fn (): int -> (this.x * 2)
)
def Bad = class () implements HasX (
    def first: int = this.twice()
    var x: int = 1
)
print(Bad().first)
```

```error
Member used before definition: x
```

## Interface default reading a string member before its definition throws on every backend

```babble
def I = interface (def name: string; def hello = fn (): string -> ("hi " + this.name))
def C = class () implements I (def early: string = this.hello(); def name: string = "bob")
print(C().early)
```

```error
Member used before definition: name
```
