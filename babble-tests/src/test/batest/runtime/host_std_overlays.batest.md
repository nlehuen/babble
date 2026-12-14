# Host OS standard library overlays parity (`std/sys`, `std/time`, `std/io`) (`BIP050-I3`, `BIP051-D7`)

```skip
wasm: host OS overlays (std/sys.secureRandomBytes, std/time.clock, std/io.fs) require JVM or Native
babblebabble: imports std/time and std/io
interpreter-lean: stuck: No such name: import
```

## Target-neutral host `runtimeInfo`, `secureRandomBytes`, and `std/time` `clock` parity

```babble
def sys = import("std/sys"); def tm = import("std/time")
def r = sys.runtimeInfo()
assert((r.target == "jvm" or r.target == "native") and r.cpuCount >= 1 and r.os.length() > 0)
assert(sys.secureRandomBytes(8).size() == 8)
def t0 = tm.clock.now()
tm.clock.sleep(tm.Duration.fromNanos(1L))
assert(tm.clock.now().since(t0).inNanos() >= 0L and tm.clock.epochMillis() > 0L)
println("STD_OK")
```

```stdout
STD_OK
```
