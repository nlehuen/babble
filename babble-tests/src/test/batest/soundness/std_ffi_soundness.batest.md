# Soundness: std/ffi withArena @BORROWED Escape Rejection (`BIP051-I6`, `BIP032`)

```skip
babblebabble, interpreter-lean: expects a front-end error
```

## withArena rejects returning @BORROWED Arena handle (non-unique lambda)

```babble
def ffi = import("std/ffi")
def leak = ffi.withArena(fn (a: mut ffi.Arena): ffi.Arena -> (a))
```

```error
Type error: expected io mut (p0: mut Arena): mut unique Arena, got (a: mut Arena): Arena
```

## withArena rejects returning @BORROWED Arena handle (unique lambda)

```babble
def ffi = import("std/ffi")
def leak = ffi.withArena(fn (a: mut ffi.Arena): unique ffi.Arena -> (a))
```

```error
Function declared unique return violates unique guarantee
```

## withArena rejects returning ByteSlice allocated from Arena

```babble
def ffi = import("std/ffi")
def leak = ffi.withArena(fn (a: mut ffi.Arena): ffi.ByteSlice -> (a.alloc(16)))
```

```error
Type error: expected io mut (p0: mut Arena): mut unique ByteSlice, got (a: mut Arena): ByteSlice
```

## withArena rejects storing @BORROWED Arena into external list

```babble
def ffi = import("std/ffi")
def stolen: mut list of mut ffi.Arena = list of mut ffi.Arena ()
def x: int = ffi.withArena(fn io (a: mut ffi.Arena): int -> (stolen.add(a); 0))
```

```error
Borrowed parameter a escapes via Java call argument: mark parameter as shared a
```
