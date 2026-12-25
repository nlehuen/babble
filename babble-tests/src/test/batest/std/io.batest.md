# Standard Library: std/io (`BIP051-I5`)

```skip
babblebabble: imports std/io
interpreter-lean: unsupported: 'io'
```

## BytesReader, BytesWriter, Seeker, and copy

```babble
def io = import("std/io")
def text = import("std/text")
def r = io.BytesReader(text.encodeUtf8("abcdef"))
assert(r.seek(2L, io.SEEK_SET) == 2L)
def w = io.BytesWriter()
def n = io.copy(r, w, 2)
assert(n == 4L)
print(w.toUtf8String())
```

```stdout
cdef
```

## BufferedWriter and BufferedReader line splitting

```babble
def io = import("std/io")
def sink = io.BytesWriter()
def bw = io.BufferedWriter(sink, 4)
bw.writeLine("alpha")
bw.writeString("beta\r\ngamma")
bw.flush()
def br = io.BufferedReader(io.BytesReader(sink.toBytes()), 4)
print(br.readLine(), "|", br.readLine(), "|", br.readLine(), "|", br.readLine() == null)
```

```stdout
alpha|beta|gamma|true
```

## Deterministic disposal via io.using on normal and throwing paths

```babble
def io = import("std/io")
var closed = 0
def Res = class () implements Closer (
    def close = fn mut io (): null -> (closed += 1; null)
    def value = fn (): int -> (7)
)
def v = io.using(Res(), fn (r: mut Res): int -> (r.value()))
try (
    io.using(Res(), fn (r: mut Res): int -> (throw exception("boom")))
) catch _ (null)
print(v, ",", closed)
```

```stdout
7,2
```

## Path normalization, join, parent, fileName, and extension

```babble
def io = import("std/io")
def p = io.Path("/usr/local/../bin/babble.jar").normalize()
def q = p.withExtension("wasm")
def rel = io.Path("a/b").join("../c.txt").normalize()
print(p.raw, "|", p.parent()!.raw, "|", p.fileName(), "|", p.extension(), "|", q.fileName(), "|", rel.raw)
```

```stdout
/usr/bin/babble.jar|/usr/bin|babble.jar|jar|babble.wasm|a/c.txt
```

## OpenFlag flagset combinations

```babble
def io = import("std/io")
def mode = flagset(io.OpenFlag.WRITE, io.OpenFlag.CREATE, io.OpenFlag.TRUNCATE)
assert(io.OpenFlag.WRITE in mode)
assert(io.OpenFlag.APPEND not in mode)
print(mode.size(), ",", (mode | io.OpenFlag.READ).has(io.OpenFlag.READ))
```

```stdout
3,true
```

## OpenFlag enum values and valueOf

```babble
def F = import("std/io").OpenFlag
var n = 0
for f in F.values() do (assert(F.valueOf(f.name) == f); n += 1)
assert(n == 6 and F.valueOf("NOPE") == null)
```
