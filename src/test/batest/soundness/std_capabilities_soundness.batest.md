# Soundness: std/io and std/sys Capabilities (`BIP051-I5`, `BIP032`)

## io.using rejects returning @BORROWED resource handle (non-unique lambda)

```babble
def io = import("std/io")
def Res = class () implements Closer (
    def close = fn io mut (): null -> (null)
)
def leak = io.using(Res(), fn (mut r: Res): Res -> (r))
```

```error
Type error: expected io mut (mut p0: Res): unique Res, got (mut r: Res): Res
```

## io.using rejects returning @BORROWED resource handle (unique lambda)

```babble
def io = import("std/io")
def Res = class () implements Closer (
    def close = fn io mut (): null -> (null)
)
def leak = io.using(Res(), fn (mut r: Res): unique Res -> (r))
```

```error
Function declared unique return violates unique guarantee
```

## io.using rejects storing @BORROWED resource into external list

```babble
def io = import("std/io")
def Res = class () implements Closer (
    def close = fn io mut (): null -> (null)
)
def stolen: list of Res = list()
def x: int = io.using(Res(), fn io (mut r: Res): unique int -> (stolen.add(r); 0))
```

```error
Type error: expected io mut (mut p0: Res): unique int, got io (mut shared r: Res): unique int
```

## Use-after-move rejected after transferring unique resource to io.using

```babble
def io = import("std/io")
def Res = class () implements Closer (
    def close = fn io mut (): null -> (null)
    def ping = fn (): int -> (1)
)
def f = fn io (): int -> (
    def r = Res()
    io.using(move(r), fn (mut h: Res): int -> (h.ping()))
    r.ping()
)
```

```error
Use of moved variable r
```

## Sealed ErrorKind cannot be forged outside its module

```babble
def io = import("std/io")
def forged = io.IoErrorKind("FAKE")
```

```error
Missing parameter: _seal
```
