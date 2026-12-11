# Soundness: std/io and std/sys Capabilities (`BIP051-I5`, `BIP032`)

```skip
babblebabble, interpreter-lean: expects a front-end error
```

## io.using rejects returning @BORROWED resource handle (non-unique lambda)

```babble
def io = import("std/io")
def Res = class () implements Closer (
    def close = fn io mut (): null -> (null)
)
def leak = io.using(Res(), fn (r: mut Res): Res -> (r))
```

```error
Type error: expected io mut (p0: mut Res): mut unique Res, got (r: mut Res): Res
```

## io.using rejects returning @BORROWED resource handle (unique lambda)

```babble
def io = import("std/io")
def Res = class () implements Closer (
    def close = fn io mut (): null -> (null)
)
def leak = io.using(Res(), fn (r: mut Res): unique Res -> (r))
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
def stolen: mut list of mut Res = list of mut Res ()
def x: int = io.using(Res(), fn io (r: mut Res): int -> (stolen.add(r); 0))
```

```error
Borrowed parameter r escapes via Java call argument: mark parameter as shared r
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
    io.using(move(r), fn (h: mut Res): int -> (h.ping()))
    r.ping()
)
```

```error
Use of moved variable r
```

## Native enum ErrorKind cannot be instantiated outside its constants

```babble
def io = import("std/io")
def forged = io.IoErrorKind("FAKE")
```

```error
Cannot instantiate enum: IoErrorKind. Use enum constants or IoErrorKind.fromValue(...)
```
