# Host 64-bit MappedFile across JVM FFM and Wasm-JS (`BIP033-D11`)

```skip
babblebabble: imports std/io
interpreter-lean: unsupported: 'io'
```

## File mmapRead with io.using deterministic close

```babble
def io = import("std/io")
def p = "/tmp/babble_mmap_test.bin"
io.fs.writeBytes(p, array of byte .of(byte(0x78), byte(0x56), byte(0x34), byte(0x12), byte(1), byte(4)))
def res = io.using(io.fs.mmapRead(p), fn io (mf: mut io.MappedFile): string -> (
    def s = mf.slice(4L, 2L)
    "" + mf.size() + "|" + mf.getIntLE(0L) + "|" + s.getByte(0L) + "|" + s.getByte(1L)
))
io.fs.remove(p)
print(res)
```

```stdout
6|305419896|1|4
```
