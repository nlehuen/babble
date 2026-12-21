# JVM std/net loopback TCP, UDP, DNS, and HTTP overlay

References: `BIP051-I5` (`std/net.jvm.ba` loopback socket handles, timeouts, close errors, and HTTP error classification).

```babble
# babble preamble
def netMod = import("std/net")
def text = import("std/text")
def time = import("std/time")

def failsNet = fn io (f: fn io (): any?): bool -> (
    try (f(); false) catch: netMod.NetError (true)
)
```

```skip
babblebabble: imports std/time; uses Java classes
interpreter-lean: unsupported: 'array'; stuck: No such name: import; unsupported: 'string'
wasm: JVM-only std/jvm spec
```

## Loopback TCP listen, connect, read, write, flush, and timeout

```babble
# babble large="exercises full TCP listener/client/accepted socket handshake, timeouts, zero-length I/O, and teardown"
def listener = netMod.net.listen(netMod.SocketAddr("127.0.0.1", 0))
def addr = listener.localAddr()
def client = netMod.net.connect(addr, time.Duration.millis(2000L))
def srv = listener.accept()
client.setReadTimeout(time.Duration.millis(1000L))
client.setReadTimeout(null)
def msg = text.encodeUtf8("ping")
assert(client.peerAddr().port == addr.port and client.write(msg, 0, 0) == 0 and client.write(msg) == 4)
client.flush()
def buf = (array of byte)(4)
assert(srv.read(buf, 0, 0) == 0 and srv.read(buf) == 4 and text.decodeUtf8(buf) == "ping")
client.close(); srv.close(); listener.close()
```

## Closed TCP stream, closed listener, and connection-refused NetErrors

```babble
# babble large="verifies post-close NetError classification across all six TcpStream/TcpListener operations plus connect refused"
def listener = netMod.net.listen(netMod.SocketAddr("127.0.0.1", 0))
def addr = listener.localAddr()
def client = netMod.net.connect(addr)
def srv = listener.accept()
client.close(); srv.close(); listener.close()
def b = (array of byte)(2)
assert(failsNet(fn io () -> (client.write(b))) and failsNet(fn io () -> (client.read(b))))
assert(failsNet(fn io () -> (client.peerAddr())) and failsNet(fn io () -> (client.setReadTimeout(null))))
assert(failsNet(fn io () -> (listener.localAddr())) and failsNet(fn io () -> (listener.accept())))
assert(failsNet(fn io () -> (netMod.net.connect(addr, time.Duration.millis(500L)))))
```

## Loopback UDP bind, sendTo, recvFrom, close, DNS resolve, and HTTP invalid URL

```babble
# babble large="exercises UDP datagram round-trip, closed UDP handle errors, loopback DNS resolution, and invalid HTTP URL"
def rx = netMod.net.bindUdp(netMod.SocketAddr("127.0.0.1", 0))
def tx = netMod.net.bindUdp(netMod.SocketAddr("127.0.0.1", 0))
def rxAddr = rx.localAddr()
def msg = text.encodeUtf8("udp!")
assert(tx.sendTo(msg, rxAddr) == 4)
def pkt = rx.recvFrom(32)
assert(text.decodeUtf8(pkt.data) == "udp!" and pkt.sender.port == tx.localAddr().port)
rx.close(); tx.close()
assert(failsNet(fn io () -> (rx.localAddr())) and failsNet(fn io () -> (rx.recvFrom(16))) and failsNet(fn io () -> (tx.sendTo(msg, rxAddr))))
assert(netMod.net.resolve("127.0.0.1").size() >= 1 and failsNet(fn io () -> (netMod.http.get("not-a-valid-url"))))
```

## Loopback HTTP 200 POST and 404 GET responses

```babble
# babble large="embeds minimal one-shot HTTP/1.1 ServerSocket responder alongside parallel client POST and GET"
def ss = java.net.ServerSocket(0, 4, java.net.InetAddress.getByName("127.0.0.1"))
def urlBase = "http://127.0.0.1:" + string(ss.getLocalPort())
def serve = fn io (code: string, body: string): int -> (
    def s = ss.accept()
    s.getInputStream().read((array of byte)(512), 0, 512)
    def out = s.getOutputStream()
    out.write(text.encodeUtf8("HTTP/1.1 " + code + "\r\nContent-Type: text/plain\r\nContent-Length: " + string(body.length()) + "\r\nConnection: close\r\n\r\n" + body))
    out.flush(); s.close(); 1
)
def hdrs = map of (string, string) ()
hdrs.put("X-T", "1")
def frozenHdrs = freeze(move(hdrs))
def t1 = java.lang.Thread(fn io (): null -> (serve("200 OK", "hi"); null))
t1.start()
def r1 = netMod.http.send(netMod.HttpRequest("POST", urlBase + "/ok", frozenHdrs, "q"))
t1.join()
assert(r1.status == 200 and r1.text() == "hi")
def t2 = java.lang.Thread(fn io (): null -> (serve("404 Not Found", "no"); null))
t2.start()
def r2 = netMod.http.get(urlBase + "/no")
t2.join()
assert(r2.status == 404 and r2.text() == "no")
ss.close()
```

## Loopback streaming HTTP open, redirect control, and io.using close (`BIP075-D2`)

```babble
# babble large="tests net.http.open streaming read, contentLength, followRedirects=false on 302, error stream, and post-close read"
def ioMod = import("std/io")
def ss = java.net.ServerSocket(0, 4, java.net.InetAddress.getByName("127.0.0.1"))
def urlBase = "http://127.0.0.1:" + string(ss.getLocalPort())
def serveRaw = fn io (rawResp: string): int -> (
    def s = ss.accept()
    s.getInputStream().read((array of byte)(512), 0, 512)
    def out = s.getOutputStream()
    out.write(text.encodeUtf8(rawResp))
    out.flush(); s.close(); 1
)
def t1 = java.lang.Thread(fn io (): null -> (serveRaw("HTTP/1.1 200 OK\r\nContent-Length: 9\r\nConnection: close\r\n\r\nstream-ok"); null))
t1.start()
def got = ioMod.using(netMod.http.open(netMod.HttpRequest("GET", urlBase + "/s", map(), null, true, 5000)), fn io (st: mut netMod.HttpStream): string -> (
    def buf = array of byte (16)
    def n0 = st.read(buf, 0, 0)
    def n1 = st.read(buf, 0, 9)
    def n2 = st.read(buf, 9, 4)
    "" + st.status() + "|" + st.contentLength() + "|" + n0 + "|" + n1 + "|" + n2 + "|" + text.decodeUtf8Lossy(buf).substring(0, n1)
))
t1.join()
assert(got == "200|9|0|9|0|stream-ok")
def t2 = java.lang.Thread(fn io (): null -> (serveRaw("HTTP/1.1 302 Found\r\nLocation: /next\r\nConnection: close\r\n\r\n"); null))
t2.start()
def redir = netMod.http.open(netMod.HttpRequest("GET", urlBase + "/r", map(), null, false, 5000))
t2.join()
assert(redir.status() == 302 and redir.headers().get("location") == "/next" and redir.contentLength() == -1L)
redir.close()
assert(redir.read(array of byte (4)) == 0)
assert(failsNet(fn io () -> (netMod.http.open(netMod.HttpRequest("GET", "bad-url")))))
ss.close()
```
