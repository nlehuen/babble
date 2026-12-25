# Standard Library: JVM Overlays (`std/ffi/jvm`, `std/time`, `std/sys`, `std/io`) (`BIP051`)

Covers deterministic JVM overlay paths in `ffi/jvm.jvm.ba`, `time.jvm.ba`, `sys.jvm.ba`, and `io.jvm.ba`. Placed under `std/jvm/` so it runs only with JVM overlays (never under `forcePortable`).

```babble
# babble preamble
def throws = fn io (g: fn io (): any?): bool -> (
    var ok = false
    try (g()) catch _ (ok = true)
    ok
)
def tmpDir = fn io (p: string): string -> (
    java.nio.file.Files.createTempDirectory(p)!.toString()
)
```

```skip
babblebabble: uses Java classes
interpreter-lean: unsupported: non-null assertion '!'
wasm: JVM-only std/jvm spec
```

## `std/ffi/jvm` conversions and class lookups

```babble
def j = import("std/ffi/jvm")
def m = map of (string, int) (); m.put("a", 1)
assert(j.toJavaList(list(1, 2)).size() == 2 and j.toJavaMap(m).size() == 1)
assert(j.classExists("java.lang.String") and not j.classExists("no.Cls"))
assert(j.requireClassName("java.lang.String") == "java.lang.String")
assert(throws(fn io (): any? -> (j.requireClassName("no.Cls"))))
```

## `std/time` JVM `clock` now, epochMillis, and sleep

```babble
def time = import("std/time")
def t0 = time.clock.now()
time.clock.sleep(time.Duration.ZERO)
time.clock.sleep(time.Duration.fromNanos(1L))
def t1 = time.clock.now()
assert(t1.since(t0).inNanos() >= 0L and time.clock.epochMillis() > 0L)
```

## `std/sys` JVM `runtimeInfo`, `env`, `secureRandomBytes`, and empty `exec`

```babble
def sys = import("std/sys")
def ri = sys.runtimeInfo()
assert(ri.target == "jvm" and ri.cpuCount >= 1 and ri.os.length() > 0)
sys.collectCycles()
assert(not same(sys.env.all(), null) and sys.env.get("__NO_SUCH_ENV__") == null)
assert(sys.secureRandomBytes(8).size() == 8 and throws(fn io (): any? -> (sys.secureRandomBytes(-1))))
assert(throws(fn io (): any? -> (sys.process.exec(list()))))
```

## `std/io` JVM `stdout`/`stderr` adapters

```babble
def io = import("std/io"); def text = import("std/text")
def empty = array of byte (0)
assert(io.stdout.write(empty, 0, 0) == 0 and io.stdout.write(text.encodeUtf8("out")) == 3)
io.stdout.flush()
assert(io.stderr.write(empty, 0, 0) == 0)
io.stderr.flush()
```

```stdout
out
```

## `std/io` JVM `fs` directory, text, stat, listDir, rename, and remove

```babble
def io = import("std/io"); def fs = io.fs; def d = tmpDir("bb-io-")
def a = io.Path(d).join("a"); def b = d + "/b"
try (
    fs.mkdirs(d); io.writeText(a, "hi")
    assert(fs.exists(a) and fs.isFile(a) and fs.isDir(d) and io.readText(a) == "hi")
    assert(fs.listDir(d).size() == 1 and fs.stat(a).size == 2L)
    fs.rename(a, b); assert(fs.remove(b))
) finally (fs.remove(a); fs.remove(d))
```

## `std/io` JVM `openWrite` handle and closed-stream guard

```babble
def io = import("std/io"); def text = import("std/text")
def d = tmpDir("bb-w-"); def f = io.Path(d).join("d").raw; def b = array of byte (4)
try (
    def w = io.fs.openWrite(f)
    assert(w.write(b, 0, 0) == 0 and w.write(text.encodeUtf8("hi")) == 2)
    w.flush(); w.close()
    assert(throws(fn io (): any? -> (w.write(b, 0, 1))))
) finally (io.fs.remove(f); io.fs.remove(d))
```

## `std/io` JVM `openWriteWithFlags` validation errors

```babble
def io = import("std/io"); def F = io.OpenFlag; def fs = io.fs
def d = tmpDir("bb-wf1-"); def f = d + "/f"
def bad = fn io (fl: flagset of F): bool -> (throws(fn io (): any? -> (fs.openWriteWithFlags(f, fl))))
try (
    assert(bad(flagset(F.READ)) and bad(flagset(F.WRITE, F.APPEND, F.TRUNCATE)) and bad(flagset(F.WRITE)))
) finally (fs.remove(d))
```

## `std/io` JVM `openWriteWithFlags` create-new

```babble
def io = import("std/io"); def F = io.OpenFlag; def fs = io.fs
def d = tmpDir("bb-wf2-"); def f = d + "/f"; def cn = flagset(F.WRITE, F.CREATE_NEW)
try (
    def w = fs.openWriteWithFlags(f, cn); io.writeText(w, "a"); w.close()
    assert(throws(fn io (): any? -> (fs.openWriteWithFlags(f, cn))) and fs.readText(f) == "a")
) finally (fs.remove(f); fs.remove(d))
```

## `std/io` JVM `openWriteWithFlags` append

```babble
def io = import("std/io"); def F = io.OpenFlag; def fs = io.fs
def d = tmpDir("bb-wf3-"); def f = d + "/f"
try (
    io.writeText(f, "a")
    def w = fs.openWriteWithFlags(f, flagset(F.WRITE, F.APPEND)); io.writeText(w, "b"); w.close()
    assert(fs.readText(f) == "ab")
) finally (fs.remove(f); fs.remove(d))
```

## `std/io` JVM `openWriteWithFlags` create and missing parent

```babble
def io = import("std/io"); def F = io.OpenFlag; def fs = io.fs
def d = tmpDir("wf4-"); def f = d + "/f"
try (
    def w = fs.openWriteWithFlags(f, flagset(F.WRITE, F.CREATE))
    io.writeText(w, "x"); w.close(); assert(fs.readText(f) == "x")
    assert(throws(fn io (): any? -> (fs.openWriteWithFlags(d + "/x/f", flagset(F.WRITE, F.CREATE_NEW)))))
) finally (fs.remove(f); fs.remove(d))
```

## `std/io` JVM `openRead` handle and closed-stream guard

```babble
def io = import("std/io"); def d = tmpDir("bb-r-")
def f = io.Path(d).join("d").raw; def b = array of byte (4)
try (
    io.writeText(f, "hi")
    def r = io.fs.openRead(f)
    assert(r.read(b, 0, 0) == 0 and r.read(b) == 2 and r.read(b) == 0)
    r.close()
    assert(throws(fn io (): any? -> (r.read(b))))
) finally (io.fs.remove(f); io.fs.remove(d))
```

## `std/io` JVM `fs` read/listDir error paths

```babble
def io = import("std/io"); def fs = io.fs; def d = tmpDir("bb-e1-")
def f = d + "/f"; def m = d + "/m"
try (
    io.writeText(f, "x")
    assert(throws(fn io (): any? -> (fs.readBytes(m))) and throws(fn io (): any? -> (fs.openRead(m))))
    assert(throws(fn io (): any? -> (fs.listDir(m))) and throws(fn io (): any? -> (fs.listDir(f))))
) finally (fs.remove(f); fs.remove(d))
```

## `std/io` JVM `fs` stat/rename error paths

```babble
def io = import("std/io"); def fs = io.fs; def d = tmpDir("bb-e2-")
def m = io.Path(d).join("m").raw
try (
    assert(throws(fn io (): any? -> (fs.stat(m))) and throws(fn io (): any? -> (fs.rename(m, d))))
) finally (fs.remove(d))
```

## `std/sys`, `std/io`, and `std/time` `BIP083` JVM overlay paths (`homeDir`, `cacheDir`, `rawStdout`/`rawStderr`, `print`/`eprint`/`eprintln`, `MappedFile`, `stopwatch`)

```babble
# babble large="exercises BIP083 JVM overlay methods for sys, io, and time without -O1 inlining"
def sys = import("std/sys")
def io = import("std/io")
def time = import("std/time")
def text = import("std/text")
def d = tmpDir("bb-bip083-")
def f = d + "/data.bin"
try (
    literally (
        def hd = sys.homeDir()
        assert(hd == null or hd.length() > 0)
        def cd = sys.cacheDir("babble-test-app")
        assert(cd == null or cd.endsWith("babble-test-app"))
        assert(throws(fn io (): any? -> (sys.process.exec(list("__babble_no_such_binary_xyz__")))))

        def empty = array of byte (0)
        assert(io.rawStdout.write(empty, 0, 0) == 0 and io.rawStderr.write(empty, 0, 0) == 0)
        io.rawStdout.flush(); io.rawStderr.flush()
        io.print(""); io.eprint(""); io.eprintln("")

        io.fs.writeBytes(f, text.encodeUtf8("ABCDEFGH"))
        io.using(io.fs.mmapRead(f), fn io (mf: mut io.MappedFile): void -> (
            def cur = io.MappedCursor()
            assert(cur.readUtf8(mf, 4) == "ABCD")
            def buf = array of byte (4)
            assert(mf.readBytes(2L, buf) == 4 and text.decodeUtf8(buf) == "CDEF")
            assert(throws(fn io (): any? -> (mf.readBytes(-1L, buf))))
            assert(throws(fn io (): any? -> (mf.readBytes(0L, buf, -1, 1))))
        ))

        def sw = time.stopwatch()
        assert(sw.elapsed().inNanos() >= 0L)
        def (rv, rdur) = time.measure(fn io (): int -> (7))
        assert(rv == 7 and rdur.inNanos() >= 0L)
    )
) finally (io.fs.remove(f); io.fs.remove(d))
```
