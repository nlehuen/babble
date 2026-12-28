# Soundness: std/io and std/sys Capabilities (`BIP051-I5`, `BIP032`)

```skip
babblebabble: imports std/io
interpreter-lean: expects a front-end error
```

## io.using rejects returning @BORROWED resource handle (non-unique lambda)

```babble
def io = import("std/io")
def Res = class () implements Closer (
    def close = fn mut io (): null -> (null)
)
def leak = io.using(Res(), fn (r: mut Res): Res -> (r))
```

```diagnostic
error[E0312]: Type error: expected mut io (p0: mut Res): mut unique Res, got (r: mut Res): Res
  --> <input>:5:28
   |
 5 | def leak = io.using(Res(), fn (r: mut Res): Res -> (r))
   |                            ^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## io.using rejects returning @BORROWED resource handle (unique lambda)

```babble
def io = import("std/io")
def Res = class () implements Closer (
    def close = fn mut io (): null -> (null)
)
def leak = io.using(Res(), fn (r: mut Res): unique Res -> (r))
```

```diagnostic
error[E0312]: Function declared unique return violates unique guarantee
  --> <input>:5:28
   |
 5 | def leak = io.using(Res(), fn (r: mut Res): unique Res -> (r))
   |                            ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0312]: Type error: expected mut io (p0: mut Res): mut unique Res, got (r: mut Res): unique Res
  --> <input>:5:28
   |
 5 | def leak = io.using(Res(), fn (r: mut Res): unique Res -> (r))
   |                            ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0306]: Cannot transfer mut borrowed to const unique (return)
  --> <input>:5:59
   |
 5 | def leak = io.using(Res(), fn (r: mut Res): unique Res -> (r))
   |                                                           ^^^
```

## io.using rejects storing @BORROWED resource into external list

```babble
def io = import("std/io")
def Res = class () implements Closer (
    def close = fn mut io (): null -> (null)
)
def stolen: mut list of mut Res = list of mut Res ()
def x: int = io.using(Res(), fn io (r: mut Res): int -> (stolen.add(r); 0))
```

```diagnostic
error[E0304]: Borrowed parameter r escapes via Java call argument: mark parameter as shared r
  --> <input>:6:69
   |
 6 | def x: int = io.using(Res(), fn io (r: mut Res): int -> (stolen.add(r); 0))
   |                                                                     ^

error[E0306]: Cannot pass mut borrowed value to non-borrow Java parameter
  --> <input>:6:69
   |
 6 | def x: int = io.using(Res(), fn io (r: mut Res): int -> (stolen.add(r); 0))
   |                                                                     ^
```

## Use-after-move rejected after transferring unique resource to io.using

```babble
def io = import("std/io")
def Res = class () implements Closer (
    def close = fn mut io (): null -> (null)
    def ping = fn (): int -> (1)
)
def f = fn io (): int -> (
    def r = Res()
    io.using(move(r), fn (h: mut Res): int -> (h.ping()))
    r.ping()
)
```

```diagnostic
error[E0305]: Use of moved variable r
  --> <input>:9:5
   |
 9 |     r.ping()
   |     ^
```

## Native enum ErrorKind cannot be instantiated outside its constants

```babble
def io = import("std/io")
def forged = io.IoErrorKind("FAKE")
```

```diagnostic
error[E0222]: Cannot instantiate enum: IoErrorKind. Use enum constants or IoErrorKind.fromValue(...)
  --> <input>:2:14
   |
 2 | def forged = io.IoErrorKind("FAKE")
   |              ^^^^^^^^^^^^^^^^^^^^^^
```
