# Standard Library: std/net (`BIP051-I5`)

```skip
babblebabble: imports std/net
interpreter-lean: stuck: No such name: import; unsupported: non-null assertion '!'; unsupported: 'map'
```

## IPv4 and IPv6 parsing and formatting

```babble
def net = import("std/net")
def v4 = net.parseIp("192.168.1.42")
def v6 = net.parseIp("::1")
def bad1 = net.parseIp("256.0.0.1")
def bad2 = net.parseIp("not-an-ip")
print(v4, "|", v6, "|", bad1 == null, "|", bad2 == null)
```

```stdout
192.168.1.42|::1|true|true
```

## URL parsing, formatting, and invalid rejection

```babble
def net = import("std/net")
def u = net.parseUrl("https://example.org:8443/v1/items?a=1#sec")!
def u2 = net.parseUrl("http://[::1]:8080/ok")!
def bad = net.parseUrl("not_a_url")
print(u.scheme, "|", u.host, "|", u.port, "|", u.path, "|", u.query, "|", u.fragment, "|", u2.host, "|", bad == null)
```

```stdout
https|example.org|8443|/v1/items|a=1|sec|::1|true
```

## SocketAddr and HttpResponse pure inspection

```babble
def net = import("std/net")
def text = import("std/text")
def run = fn (): string -> (
    def addr = net.SocketAddr("127.0.0.1", 8080)
    def hdrs = map of (string, string) ()
    hdrs.put("content-type", "text/plain")
    def resp = net.HttpResponse(200, freeze(move(hdrs)), text.encodeUtf8("ok"))
    addr.toString() + "|" + resp.status + "|" + resp.text()
)
print(run())
```

```stdout
127.0.0.1:8080|200|ok
```

## BytesHttpStream streaming read and io.using close (`BIP075-D2`)

```babble
def n = import("std/net"); def io = import("std/io"); def t = import("std/text")
def s = n.BytesHttpStream(200, map(entry("k", "v")), io.BytesReader(t.encodeUtf8("hi")), 2L)
print(io.using(move(s), fn io (st: mut n.HttpStream): string -> (
    def b = array of byte (2)
    "" + st.status() + "|" + st.contentLength() + "|" + st.headers().get("k") + "|" + st.read(b) + "|" + t.decodeUtf8(b)
)))
```

```stdout
200|2|v|2|hi
```
