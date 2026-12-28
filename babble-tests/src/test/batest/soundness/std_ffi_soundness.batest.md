# Soundness: std/ffi withArena @BORROWED Escape Rejection (`BIP051-I6`, `BIP032`)

```skip
babblebabble: accepts an invalid program; reports a different diagnostic
interpreter-lean: expects a front-end error
```

## withArena rejects returning @BORROWED Arena handle (non-unique lambda)

```babble
def ffi = import("std/ffi")
def leak = ffi.withArena(fn (a: mut ffi.Arena): ffi.Arena -> (a))
```

```diagnostic
error[E0312]: Type error: expected mut io (p0: mut Arena): mut unique Arena, got (a: mut Arena): Arena
  --> <input>:2:26
   |
 2 | def leak = ffi.withArena(fn (a: mut ffi.Arena): ffi.Arena -> (a))
   |                          ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## withArena rejects returning @BORROWED Arena handle (unique lambda)

```babble
def ffi = import("std/ffi")
def leak = ffi.withArena(fn (a: mut ffi.Arena): unique ffi.Arena -> (a))
```

```diagnostic
error[E0312]: Function declared unique return violates unique guarantee
  --> <input>:2:26
   |
 2 | def leak = ffi.withArena(fn (a: mut ffi.Arena): unique ffi.Arena -> (a))
   |                          ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0312]: Type error: expected mut io (p0: mut Arena): mut unique Arena, got (a: mut Arena): unique Arena
  --> <input>:2:26
   |
 2 | def leak = ffi.withArena(fn (a: mut ffi.Arena): unique ffi.Arena -> (a))
   |                          ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0306]: Cannot transfer mut borrowed to const unique (return)
  --> <input>:2:69
   |
 2 | def leak = ffi.withArena(fn (a: mut ffi.Arena): unique ffi.Arena -> (a))
   |                                                                     ^^^
```

## withArena rejects returning ByteSlice allocated from Arena

```babble
def ffi = import("std/ffi")
def leak = ffi.withArena(fn (a: mut ffi.Arena): ffi.ByteSlice -> (a.alloc(16)))
```

```diagnostic
error[E0312]: Type error: expected mut io (p0: mut Arena): mut unique ByteSlice, got (a: mut Arena): ByteSlice
  --> <input>:2:26
   |
 2 | def leak = ffi.withArena(fn (a: mut ffi.Arena): ffi.ByteSlice -> (a.alloc(16)))
   |                          ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## withArena rejects storing @BORROWED Arena into external list

```babble
def ffi = import("std/ffi")
def stolen: mut list of mut ffi.Arena = list of mut ffi.Arena ()
def x: int = ffi.withArena(fn io (a: mut ffi.Arena): int -> (stolen.add(a); 0))
```

```diagnostic
error[E0304]: Borrowed parameter a escapes via Java call argument: mark parameter as shared a
  --> <input>:3:73
   |
 3 | def x: int = ffi.withArena(fn io (a: mut ffi.Arena): int -> (stolen.add(a); 0))
   |                                                                         ^

error[E0306]: Cannot pass mut borrowed value to non-borrow Java parameter
  --> <input>:3:73
   |
 3 | def x: int = ffi.withArena(fn io (a: mut ffi.Arena): int -> (stolen.add(a); 0))
   |                                                                         ^
```
