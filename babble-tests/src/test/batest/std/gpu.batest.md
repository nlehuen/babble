# Standard Library: std/gpu (`BIP092-D10`)

```skip
interpreter-lean: stuck: No such name: import
```

## Portable device availability and limits query

```babble
def gpu = import("std/gpu")
def avail = gpu.isAvailable()
def name = gpu.deviceName()
def maxBuf = gpu.maxBufferSize()
if avail then (
    assert(name.length() > 0 and maxBuf > 0L)
) else (
    assert(name == "" and maxBuf == 0L)
)
```

## Portable VRAM telemetry, budget cap, and sync hooks

```babble
def gpu = import("std/gpu")
assert(gpu.vramUsedBytes() >= 0L)
gpu.setVramBudgetBytes(64L * 1024L * 1024L)
gpu.sync()
gpu.setVramBudgetBytes(0L)
```
