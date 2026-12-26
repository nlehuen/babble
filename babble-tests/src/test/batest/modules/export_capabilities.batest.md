# Capabilities of imported values (`BIP053`)

An importer reads an exported value with the capability it has in its own module: `const shared` unless the export is declared `mut` or its initializer gives a mutable value.

```babble
# babble module=xc_lib.ba
export def Named = interface (
    def name: string
)
export def Real = class () implements Named (
    def name: string = "real"
)
export def Box = class (var v: int) (
    def set = fn mut (x: int): void -> (this.v = x)
)
export def named: Named = Real()
export def frozenBox: Box = Box(1)
export def xs: list of int = list(1)
export def mutBox: mut Box = Box(1)
export def plainBox = Box(1)
def one = 1
export def branchBox = if one > 0 then (Box(1)) else (Box(2))
export def keep = fn (b: shared Box): shared Box -> (b)
export def keepNamed = fn (n: shared Named): shared Named -> (n)
```

```babble
# babble module=xc_facade.ba
def lib = import("xc_lib.ba")
export def frozenBox = lib.frozenBox
export def mutBox = lib.mutBox
```

```babble
# babble preamble
def lib = import("xc_lib.ba")
def facade = import("xc_facade.ba")
```

## A read-only export goes to a `shared` parameter, directly and through a re-export

```babble
assert(lib.keepNamed(lib.named).name == "real")
assert(lib.keep(lib.frozenBox).v == 1)
assert(lib.keep(facade.frozenBox).v == 1)
```

## Exports declared or inferred `mut` stay mutable for importers

```babble
lib.mutBox.set(5)
assert(lib.mutBox.v == 5 and facade.mutBox.v == 5)
facade.mutBox.set(6)
assert(lib.mutBox.v == 6)
lib.plainBox.set(7)
assert(lib.plainBox.v == 7)
lib.branchBox.set(8)
assert(lib.branchBox.v == 8)
```

## A read-only list export cannot be mutated by an importer

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
lib.xs.add(2)
```

```diagnostic
error[E0312]: Cannot call mut method add on const shared value
  --> <input>:3:1
   |
 3 | lib.xs.add(2)
   | ^^^^^^^^^^^^^
```

## A read-only export cannot be mutated by an importer

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
lib.frozenBox.set(2)
```

```diagnostic
error[E0312]: Cannot call mut method on const shared value
  --> <input>:3:1
   |
 3 | lib.frozenBox.set(2)
   | ^^^^^^^^^^^^^^^^^^^^
```

## A read-only export cannot be mutated through a re-export

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
facade.frozenBox.set(2)
```

```diagnostic
error[E0312]: Cannot call mut method on const shared value
  --> <input>:3:1
   |
 3 | facade.frozenBox.set(2)
   | ^^^^^^^^^^^^^^^^^^^^^^^
```

## A read-only export cannot be bound as `mut`

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def b: mut lib.Box = lib.frozenBox
b.set(2)
```

```diagnostic
error[E0306]: Cannot transfer const shared to mut borrowed (local b)
  --> <input>:3:1
   |
 3 | def b: mut lib.Box = lib.frozenBox
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## A `mut` export cannot go to a `shared` parameter

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def r = lib.keep(lib.mutBox)
```

```diagnostic
error[E0312]: Cannot pass mut shared value to const shared parameter
  --> <input>:3:18
   |
 3 | def r = lib.keep(lib.mutBox)
   |                  ^^^^^^^^^^
```
