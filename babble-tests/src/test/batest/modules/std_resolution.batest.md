# Standard library module resolution (`BIP051-D3`, `BIP051-D4`)

```skip
interpreter-lean: expects a front-end error; unsupported: Java interfaces; unsupported: 'is'
```

## Import embedded `std/atoms` and implement `Closer`

```babble
def atoms = import("std/atoms")
var closed = false
def Handle = class () implements atoms.Closer (
    def close = fn io (): null -> (closed = true; null)
)
def h: mut atoms.Closer = Handle()
h.close()
assert(closed)
```

## Reject `import("std/atoms.ba")` with actionable hint

```babble
# skip interpreter-babble-wasm-o2: expects a front-end error
def a = import("std/atoms.ba")
```

```diagnostic
error[E0112]: Use import("std/atoms") without the .ba suffix for standard library modules
  --> <input>:1:9
   |
 1 | def a = import("std/atoms.ba")
   |         ^^^^^^^^^^^^^^^^^^^^^^
```

## Reject missing standard library module with clear diagnostic

```babble
# skip babblebabble: expects a front-end error
def missing = import("std/does_not_exist")
```

```diagnostic
error[E0201]: No such standard library module: std/does_not_exist
  --> <input>:1:15
   |
 1 | def missing = import("std/does_not_exist")
   |               ^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Implicit prelude atom types work in runtime is checks

```babble
def sys = import("std/sys")
def x: any = sys.SystemAllocator()
def c: any = "abc"
assert(x is Allocator)
assert(not (c is Comparator))
assert(not (c is Appendable))
assert(not (c is Allocator))
```
