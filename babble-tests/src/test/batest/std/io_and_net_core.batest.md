# Standard Library: `std/io` and `std/net` Portable Core Edge Cases (`BIP051`)

Covers `BytesReader`, `BytesWriter`, `BufferedReader`, `BufferedWriter`, `copy`, `using`, `Path`, `parseIpv4`, `parseIp`, `parseUrl`, `Url.toString`, and `HttpResponse`.

```babble
# babble preamble
def io = import("std/io")
def text = import("std/text")
def throws = fn io (g: fn io (): any?): bool -> (
    var ok = false
    try (g()) catch _ (ok = true)
    ok
)
```

```skip
babblebabble: imports std/io
interpreter-lean: unsupported: 'io'; stuck: No such name: import; unsupported: interface 'io'; unsupported: 'map'; unsupported: 'match'
```

## `BytesReader` read, seek modes, and clamping

```babble
def r = io.BytesReader(text.encodeUtf8("abcdef"))
def b = array of byte (4)
assert(r.read(b, 0, 0) == 0 and r.read(b, 0, 2) == 2 and r.seek(1L, io.SEEK_CUR) == 3L)
assert(r.seek(-1L, io.SEEK_END) == 5L and r.seek(99L, io.SEEK_SET) == 6L and r.read(b) == 0)
r.close()
```

## `BytesReader` error guards

```babble
def r = io.BytesReader(text.encodeUtf8("abcd"))
def b = array of byte (4)
assert(throws(fn io (): any? -> (r.read(b, -1, 1))) and throws(fn io (): any? -> (r.read(b, 3, 2))))
assert(throws(fn io (): any? -> (r.seek(-1L, io.SEEK_SET))) and throws(fn io (): any? -> (r.seek(0L, 9))))
```

## `BytesWriter` growth, range errors, and `readAllText`

```babble
def w = io.BytesWriter(8)
def big = text.encodeUtf8("0123456789abcdef0123456789abcdef")
assert(w.write(big, 0, 0) == 0 and w.write(big, 0, 4) == 4 and w.write(big) == 32)
assert(w.size() == 36 and w.toUtf8String().length() == 36)
assert(throws(fn io (): any? -> (w.write(big, -1, 1))) and throws(fn io (): any? -> (w.write(big, 30, 5))))
w.flush(); w.close()
```

## `BufferedReader` partial fills, CRLF stripping, and `readAllText`

```babble
def r = io.BufferedReader(io.BytesReader(text.encodeUtf8("a\r\nb\n")), 0)
def d = array of byte (4)
assert(r.read(d, 0, 0) == 0 and r.read(d, 0, 1) == 1)
assert(r.readLine() == "" and r.readLine() == "b" and r.readLine() == null and r.read(d, 0, 2) == 0)
assert(io.BufferedReader(io.BytesReader(text.encodeUtf8("xy")), 2).readAllText() == "xy")
```

## `BufferedWriter` buffering, bypass, and short-write `BROKEN_PIPE`

```babble
def bw = io.BytesWriter(4)
def out = io.BufferedWriter(bw, 4)
out.write(text.encodeUtf8(""), 0, 0); out.writeString("ab"); out.writeString("cd")
out.writeLine("efghi"); out.flush()
assert(bw.toUtf8String() == "abcdefghi\n")
```

## `copy` and `BufferedWriter` `BROKEN_PIPE` plus `using`

```babble
def Zero = class () implements io.Writer (
    def write = fn mut (buf: array of byte, offset: int = 0, len: int = -1): int -> (0)
    def flush = fn mut (): null -> (null)
)
assert(throws(fn io (): any? -> (io.copy(io.BytesReader(text.encodeUtf8("a")), Zero(), 0))))
def bw = io.BufferedWriter(Zero(), 8); bw.writeString("a")
assert(throws(fn io (): any? -> (bw.flush())))
```

## `using` closes resource after callback

```babble
def n = io.using(io.BytesReader(text.encodeUtf8("ok")), fn (r: mut io.BytesReader): int -> (r.read(array of byte (2))))
assert(n == 2)
```

## `Path` normalization, Windows slashes, and `join`

```babble
assert(not io.Path("").isAbsolute() and io.Path("/a").isAbsolute() and io.Path("C:\\x").isAbsolute())
assert(io.Path("a\\b/.././c").normalize().raw == "a/c" and io.Path("../a/../../b").normalize().raw == "../../b")
assert(io.Path("/../a").normalize().raw == "/a" and io.Path(".").normalize().raw == ".")
assert(io.Path("a").join("").raw == "a" and io.Path("a").join(io.Path("/b")).raw == "/b")
```

## `Path` `join`, `fileName`, `parent`, and `extension`

```babble
assert(io.Path(".").join("x").raw == "x" and io.Path("a/").join("b").raw == "a/b")
assert(io.Path("/").fileName() == null and io.Path("a").fileName() == "a" and io.Path("/a/b").fileName() == "b")
assert(io.Path("/").parent() == null and io.Path("a").parent() == null and io.Path("/a").parent() == io.Path("/"))
```

## `Path` `extension`, `withExtension`, and `IoErrorKind.toString`

```babble
assert(io.Path("/").extension() == null and io.Path(".env").extension() == null and io.Path("a.").extension() == null)
assert(io.Path("a/b.txt").withExtension("md").raw == "a/b.md" and io.Path("b.txt").withExtension("").raw == "b")
assert(io.Path("/").withExtension("x").raw == "/" and io.Path("a").toString() == "a")
assert(io.IoErrorKind.NOT_FOUND.toString() == "NOT_FOUND")
```

## `IoErrorKind` enum `values` and `valueOf`

```babble
def K = io.IoErrorKind
assert(K.values().size() == 10 and K.valueOf("NOPE") == null)
for k in K.values() do (assert(K.valueOf(k.name) == k))
```

## `IoErrorKind` exhaustive `match`

```babble
def K = io.IoErrorKind
def f = fn (k: io.IoErrorKind): int -> (
    match k
    case K.NOT_FOUND or K.PERMISSION_DENIED or K.ALREADY_EXISTS then (1)
    case K.IS_DIRECTORY or K.NOT_DIRECTORY or K.BROKEN_PIPE then (2)
    case K.UNEXPECTED_EOF or K.INVALID_DATA or K.UNSUPPORTED or K.OTHER then (3)
)
assert(f(K.NOT_FOUND) == 1 and f(K.BROKEN_PIPE) == 2 and f(K.OTHER) == 3)
```

## `std/net` `parseIpv4` and `parseIp` edge cases

```babble
def net = import("std/net")
def v4 = net.parseIpv4("1.2.3.4")
assert(v4 != null and v4.toString() == "1.2.3.4" and net.parseIpv4("") == null)
assert(net.parseIpv4("1.2.3.4.5") == null and net.parseIpv4("1234.0.0.1") == null)
assert(net.parseIpv4("1.a.0.1") == null and net.parseIpv4("256.0.0.1") == null and net.parseIpv4("1.2.3") == null)
```

## `std/net` IPv6, `SocketAddr`, and `NetErrorKind`

```babble
def net = import("std/net")
def v6 = net.parseIp("::1")
assert(net.parseIp("1.2.3.4") != null and v6 != null and v6.toString() == "::1")
assert(net.parseIp(":z") == null and net.parseIp("x") == null)
assert(net.SocketAddr("h", 80).toString() == "h:80" and net.NetErrorKind.HTTP_ERROR.toString() == "HTTP_ERROR")
```

## `std/net` `parseUrl` and `Url.toString`

```babble
def net = import("std/net")
def u1 = net.parseUrl("https://[::1]:8443/p?q=1#f")
assert(u1 != null and u1.toString() == "https://::1:8443/p?q=1#f")
def u2 = net.parseUrl("http://a.io")
assert(u2 != null and u2.toString() == "http://a.io/")
assert(net.parseUrl("no-scheme") == null and net.parseUrl("http:///p") == null and net.parseUrl("http://[::1") == null)
```

## `std/net` `parseUrl` invalid authority and port guards

```babble
def net = import("std/net")
assert(net.parseUrl("http://[::1]x") == null and net.parseUrl("http://[::1]:0") == null)
assert(net.parseUrl("http://a:99999") == null and net.parseUrl("http://:80") == null)
assert(net.parseUrl("http://[::1]/ok") != null and net.parseUrl("http://a:80/ok") != null)
```

## `std/net` `HttpRequest` and `HttpResponse`

```babble
def net = import("std/net")
def req = net.HttpRequest("GET", "http://a.io")
def resp = net.HttpResponse(200, map(), text.encodeUtf8("hi"))
assert(req.method == "GET" and resp.text() == "hi" and resp.bytes().size() == 2)
def br = resp.body()
assert(io.readAllText(br) == "hi")
resp.close()
```

## `NetErrorKind` enum `values` and `valueOf`

```babble
def net = import("std/net")
def K = net.NetErrorKind
assert(K.values().size() == 8 and K.valueOf("NOPE") == null)
for k in K.values() do (assert(K.valueOf(k.name) == k))
```

## `NetErrorKind` exhaustive `match`

```babble
def net = import("std/net")
def K = net.NetErrorKind
def f = fn (k: net.NetErrorKind): int -> (
    match k
    case K.CONNECTION_REFUSED or K.TIMED_OUT or K.DNS_FAILED then (1)
    case K.INVALID_URL or K.HTTP_ERROR or K.ADDR_IN_USE then (2)
    case K.UNSUPPORTED or K.OTHER then (3)
)
assert(f(K.CONNECTION_REFUSED) == 1 and f(K.HTTP_ERROR) == 2 and f(K.OTHER) == 3)
```
