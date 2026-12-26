# Layer-3 `std/test/host` Temp Directories, Snapshots, and CLI Entry Point (`BIP088`)

Exercises `std/test/host` (`test_host_core.ba`, `host.jvm.ba`): `tempDir`, `tempDirWith`, `removeRecursive`, `expectSnapshot`/`assertSnapshot` (text & binary), `ClockRunnerHooks`, `runMain`, and `runMainWith`. Placed under `std/jvm/` so it runs only with JVM overlays (never under `forcePortable`).

```babble
# babble preamble
def test = import("std/test")
def host = import("std/test/host")
def io = import("std/io")
def time = import("std/time")
def SB = type test.SuiteBuilder
def C = type test.Context
def mkCtx = fn (upd: bool, dir: string, stem: string): mut unique C -> (
    test.Context("t", 0L, null, upd, dir, stem)
)
def run1 = fn io (f: shared fn io (t: mut C): void): test.RunReport -> (
    test.run(test.suite("s", fn (s: mut SB): void -> (s.test("t", f))))
)
def okSuite = fn (): test.Suite -> (
    test.suite("m", fn (s: mut SB): void -> (
        s.test("a", fn (t: mut C): void -> (t.assertTrue(true)))
        s.skip("later", "b", fn (t: mut C): void -> ())
    ))
)
```

```skip
babblebabble: imports std/io
interpreter-lean: imports std/test/host
wasm: JVM-only std/jvm spec
```

## TempDir creates directory and removes nested files on cleanup

```babble
var created = ""
def rep = run1(fn io (t: mut C): void -> (
    def d = host.tempDir(t); created = d
    io.fs.mkdirs(d + "/sub"); io.fs.writeText(d + "/sub/f.txt", "hello")
    def d2 = host.tempDir(t); def _ = io.fs.remove(d2)
    t.assertTrue(io.fs.exists(d + "/sub/f.txt"))
))
assert(rep.ok and created.length() > 0 and not io.fs.exists(created))
```

## TempDirWith takes `io.fs` and removes the directory on cleanup

```babble
var created = ""
def rep = run1(fn io (t: mut C): void -> (
    def d = host.tempDirWith(t, io.fs, time.clock, host.tempDir(t)); created = d
    t.assertTrue(io.fs.isDir(d))
))
assert(rep.ok and created.length() > 0 and not io.fs.exists(created))
```

## TempDir skips the names that are taken

```babble
def core = import("std/internal/test_host_core")
assert(run1(fn io (t: mut C): void -> (
    def d = host.tempDir(t); def clk = time.FakeClock(7L, 0L)
    for i in 0..<9 do (t.assertTrue(io.fs.mkdir(d + "/babble-test-7-" + i)))
    t.assertEq(core.createTempDir(io.fs, clk, d), d + "/babble-test-7-9")
    t.assertEq(io.fs.listDir(d).size(), 10)
)).ok)
```

## Text snapshot create, match, and normalize newlines

```babble
assert(run1(fn io (t: mut C): void -> (
    def d = host.tempDir(t)
    def c1 = mkCtx(false, d, "my_1-test"); def c2 = mkCtx(true, d, "my_1-test")
    t.assertFalse(host.expectSnapshotTextWith(c1, "g_1-2!", "hi\r\n", io.fs, d))
    host.assertSnapshotTextWith(c2, "g_1-2!", "hi\n", io.fs, d)
    host.assertSnapshotTextWith(c1, "g_1-2!", "hi\r\n", io.fs, d)
)).ok)
```

## Text snapshot mismatch and update overwrite

```babble
assert(run1(fn io (t: mut C): void -> (
    def d = host.tempDir(t)
    def c1 = mkCtx(false, d, "st"); def c2 = mkCtx(true, d, "st")
    host.assertSnapshotTextWith(c2, "s", "old\n", io.fs, d)
    t.assertFalse(host.expectSnapshotTextWith(c1, "s", "new\n", io.fs, d))
    host.assertSnapshotTextWith(c2, "s", "new\n", io.fs, d)
)).ok)
```

## Binary snapshot create and match

```babble
assert(run1(fn io (t: mut C): void -> (
    def d = host.tempDir(t); def b1 = (array of byte).of(byte(1), byte(2))
    def c1 = mkCtx(false, d, ""); def c2 = mkCtx(true, d, "")
    t.assertFalse(host.expectSnapshotBytesWith(c1, "", b1, io.fs, d))
    host.assertSnapshotBytesWith(c2, "", b1, io.fs, d)
    host.assertSnapshotBytesWith(c1, "", b1, io.fs, d)
)).ok)
```

## Binary snapshot mismatch and overwrite

```babble
assert(run1(fn io (t: mut C): void -> (
    def d = host.tempDir(t); def b1 = (array of byte).of(byte(1)); def b2 = (array of byte).of(byte(9))
    def c1 = mkCtx(false, d, "b"); def c2 = mkCtx(true, d, "b")
    host.assertSnapshotBytesWith(c2, "b", b1, io.fs, d)
    t.assertFalse(host.expectSnapshotBytesWith(c1, "b", b2, io.fs, d))
    host.assertSnapshotBytesWith(c2, "b", b2, io.fs, d)
)).ok)
```

## AssertSnapshot aborts on missing text and binary snapshots

```babble
assert(run1(fn io (t: mut C): void -> (
    def c = mkCtx(false, host.tempDir(t), "s")
    var a1 = false; try (host.assertSnapshot(c, "m1", "x")) catch _ (a1 = true)
    var a2 = false; try (host.assertSnapshot(c, "m2", array of byte (1))) catch _ (a2 = true)
    t.assertTrue(a1 and a2)
)).ok)
```

## ExpectSnapshot overloads report missing text and binary snapshots

```babble
assert(run1(fn io (t: mut C): void -> (
    def c = mkCtx(false, host.tempDir(t), "s")
    t.assertFalse(host.expectSnapshot(c, "m3", "x"))
    t.assertFalse(host.expectSnapshot(c, "m4", array of byte (1)))
)).ok)
```

## RunMainWith help and list modes

```babble
def clk: mut shared time.Clock = time.FakeClock(0L, 0L)
def s = okSuite()
assert(host.runMainWith(list(s), list("--help"), clk).ok)
assert(host.runMain(list(s), list("--list")).summary.tests == 2)
```

```stdout
# stdout regex
.*Usage: babble-test.*Listed 2 tests across 1 suites.*
```

## RunMainWith verbose and json modes

```babble
def clk: mut shared time.Clock = time.FakeClock(0L, 0L)
def s = okSuite()
assert(host.runMainWith(list(s), list("--verbose"), clk).ok)
assert(host.runMainWith(list(s), list("--json"), clk).ok)
```

```stdout
# stdout regex
.*PASS m::a \(0ms\).*SKIP m::b \(0ms\).*"ok":true.*
```

## RunMainWith throws on failing suite

```babble
def clk: mut shared time.Clock = time.FakeClock(0L, 0L)
def sBad = test.suite("bad", fn (s: mut SB): void -> (
    s.test("f", fn (t: mut C): void -> (t.assertEq(1, 2, "nope")))
    s.test("e", fn io (t: mut C): void -> (throw exception("kaboom")))
))
var th = false; try (host.runMainWith(list(sBad), list(), clk)) catch _: exception (th = true); assert(th)
```

```stdout
# stdout regex
.*FAIL bad::f: nope.*FAIL bad::e: .*kaboom.*FAIL: 0 passed, 2 failed, 0 skipped \(1 suites, 0ms\).*
```

## ClockRunnerHooks prints errorMessage when failures list is empty

```babble
def clk: mut shared time.Clock = time.FakeClock(0L, 0L)
def h = host.ClockRunnerHooks(clk)
h.onTestEnd(test.TestResult("x", "x", list(), list(), test.TestStatus.ERRORED, 0L, 0, 0, list(), list(), "", "em"))
```

```stdout
FAIL x: em
```

## Snapshot fallbackBaseDir used when Context snapshotDir is empty

```babble
assert(run1(fn io (t: mut C): void -> (
    def d = host.tempDir(t)
    def c = mkCtx(true, "", "fb")
    host.assertSnapshotTextWith(c, "s", "ok", io.fs, d)
    t.assertTrue(host.expectSnapshotTextWith(mkCtx(false, "", "fb"), "s", "ok", io.fs, d))
)).ok)
```
