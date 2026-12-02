# Soundness: std/ffi withArena @BORROWED Escape Rejection (`BIP051-I6`, `BIP032`)

## withArena rejects returning @BORROWED Arena handle (non-unique lambda)

```babble
def ffi = import("std/ffi")
def leak = ffi.withArena(fn (mut a: ffi.Arena): ffi.Arena -> (a))
```

```error
Type error: expected io mut (mut p0: Arena): unique Arena, got (mut a: Arena): Arena
```

## withArena rejects returning @BORROWED Arena handle (unique lambda)

```babble
def ffi = import("std/ffi")
def leak = ffi.withArena(fn (mut a: ffi.Arena): unique ffi.Arena -> (a))
```

```error
Function declared unique return violates unique guarantee
```

## withArena rejects returning ByteSlice allocated from Arena

```babble
def ffi = import("std/ffi")
def leak = ffi.withArena(fn (mut a: ffi.Arena): ffi.ByteSlice -> (a.alloc(16)))
```

```error
Type error: expected io mut (mut p0: Arena): unique ByteSlice, got (mut a: Arena): ByteSlice
```

## withArena rejects storing @BORROWED Arena into external list

```babble
def ffi = import("std/ffi")
def stolen: list of ffi.Arena = list()
def x: int = ffi.withArena(fn io (mut a: ffi.Arena): unique int -> (stolen.add(a); 0))
```

```error
Type error: expected io mut (mut p0: Arena): unique int, got io (mut shared a: Arena): unique int
```
