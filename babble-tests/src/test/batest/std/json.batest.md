# Layer 1 `std/json` RFC 8259 Parser, Serializer, and `sealed interface JsonVal` (`BIP104-I2`)

Covers `std/json` parsing, serialization, control-character and quote escaping, typed accessors (direct and first-class tear-offs), pre-serialized `JRaw` helpers, exhaustive `match` over `sealed interface JsonVal`, and malformed input rejection.

```babble
# babble preamble
def json = import("std/json")
def tag = fn (v: json.JsonVal): string -> (
    match v
        case is json.JNull then ("null")
        case is json.JBool(def b) then ("b:" + b)
        case is json.JInt(def n) then ("i:" + n)
        case is json.JFloat(def d) then ("f:" + d)
        case is json.JStr(def s) then ("s:" + s)
        case is json.JArr(def xs) then ("a:" + xs.size())
        case is json.JObj(def fs) then ("o:" + fs.size())
        case is json.JRaw(def r) then ("r:" + r)
)
def c0 of R = fn (f: fn (): R): R -> (literally (f)())
def c1 of (A, R) = fn (f: fn (A): R, a: A): R -> (literally (f)(a))
def c2 of (A, B, R) = fn (f: fn (A, B): R, a: A, b: B): R -> (literally (f)(a, b))
```

```skip
interpreter-lean: stuck: No such name: import
```

## Exhaustive `match` over `sealed interface JsonVal` constructors

```babble
assert(tag(c0(json.JsonNull)) == "null" and tag(c1(json.JsonBool, true)) == "b:true")
assert(tag(c1(json.JsonInt, 42L)) == "i:42" and tag(c1(json.JsonFloat, 1.5)) == "f:1.5")
assert(tag(c1(json.JsonStr, "x")) == "s:x" and tag(c1(json.JsonRaw, "0")) == "r:0")
assert(tag(json.JsonArr(freeze(list(json.JNULL)))) == "a:1" and tag(json.JsonObj(freeze(map()))) == "o:0")
```

## Parsing objects, strings, booleans, and nested containers

```babble
def doc = json.parse(" \t\n\r{ \"name\": \"Ada\", \"ok\": true, \"xs\": [1, false, null], \"sub\": {\"k\": 9} }\r\n\t ")!
assert(json.isObj(doc) and json.getStr(doc, "name")! == "Ada" and json.getBool(doc, "ok")!)
assert(json.getArr(doc, "xs")!.size() == 3 and json.getInt(json.getObj(doc, "sub"), "k")! == 9)
```

## Top-level numbers, scientific notation, and numeric accessors

```babble
assert(json.asLong(json.parse("-99\t "))! == -99L and json.asFloat(json.parse("1.5E+2"))! == 150.0)
def nums = json.parse("{\"n\": -7, \"w\": 2.5e1, \"negExp\": 4e-1}")!
assert(json.getInt(nums, "n")! == -7 and json.getLong(nums, "w")! == 25L)
assert(json.getFloat(nums, "n")! == -7.0 and json.getFloat(nums, "negExp")! == 0.4)
```

## First-class tear-offs for `isObj`, `asObj`, and `asArr`

```babble
def obj = json.parse("{\"a\":1}")
def arr = json.parse("[1]")
def s: json.JsonVal? = json.JsonStr("x")
assert(c1(json.isObj, obj) and not c1(json.isObj, s) and not c1(json.isObj, null))
assert(c1(json.asObj, obj) != null and c1(json.asObj, s) == null)
assert(c1(json.asArr, arr) != null and c1(json.asArr, s) == null)
```

## First-class tear-offs for `asStr` and `asBool`

```babble
def obj = json.parse("{\"a\":1}")
def s: json.JsonVal? = json.JsonStr("x")
def bf: json.JsonVal? = json.JsonBool(false)
assert(c1(json.asStr, s)! == "x" and c1(json.asStr, obj) == null)
assert(c1(json.asBool, bf) == false and c1(json.asBool, s) == null)
```

## First-class tear-offs for `asLong` and `asInt` across `JInt` and `JFloat`

```babble
def ji: json.JsonVal? = json.JsonInt(12L)
def jf: json.JsonVal? = json.JsonFloat(9.75)
def js: json.JsonVal? = json.JsonStr("n")
assert(c1(json.asLong, ji)! == 12L and c1(json.asLong, jf)! == 9L and c1(json.asLong, js) == null)
assert(c1(json.asInt, ji)! == 12 and c1(json.asInt, jf)! == 9 and c1(json.asInt, js) == null)
```

## First-class tear-offs for `asFloat` across `JFloat` and `JInt`

```babble
def ji: json.JsonVal? = json.JsonInt(12L)
def jf: json.JsonVal? = json.JsonFloat(9.75)
def js: json.JsonVal? = json.JsonStr("n")
assert(c1(json.asFloat, jf)! == 9.75 and c1(json.asFloat, ji)! == 12.0 and c1(json.asFloat, js) == null)
```

## First-class tear-offs for `getField`, `getStr`, `getInt`, and `getLong`

```babble
def d = json.parse("{\"s\":\"v\",\"i\":3}")
def s: json.JsonVal? = json.JsonStr("x")
assert(c2(json.getField, d, "s") != null and c2(json.getField, d, "z") == null and c2(json.getField, s, "s") == null)
assert(c2(json.getStr, d, "s")! == "v" and c2(json.getInt, d, "i")! == 3 and c2(json.getLong, d, "i")! == 3L)
assert(c2(json.getInt, s, "i") == null)
```

## First-class tear-offs for `getFloat`, `getBool`, `getObj`, and `getArr`

```babble
def d = json.parse("{\"f\":1.5,\"b\":true,\"o\":{},\"a\":[1],\"i\":3}")
def s: json.JsonVal? = json.JsonStr("x")
assert(c2(json.getFloat, d, "f")! == 1.5 and c2(json.getBool, d, "b")! and c2(json.getArr, d, "a")!.size() == 1)
assert(c2(json.getObj, d, "o") != null and c2(json.getObj, d, "i") == null and c2(json.getObj, s, "o") == null)
```

## First-class numeric field lookup tear-offs on non-objects and coerced numbers

```babble
def d = json.parse("{\"s\":\"v\",\"i\":3,\"f\":2.5}")
def s: json.JsonVal? = json.JsonStr("x")
assert(c2(json.getLong, s, "i") == null and c2(json.getLong, d, "s") == null and c2(json.getLong, d, "f")! == 2L)
assert(c2(json.getFloat, s, "f") == null and c2(json.getFloat, d, "s") == null and c2(json.getFloat, d, "i")! == 3.0)
```

## First-class string, boolean, and array field lookup tear-offs on mismatches

```babble
def d = json.parse("{\"s\":\"v\",\"i\":3}")
def s: json.JsonVal? = json.JsonStr("x")
assert(c2(json.getStr, s, "s") == null and c2(json.getStr, d, "i") == null)
assert(c2(json.getBool, s, "b") == null and c2(json.getBool, d, "s") == null)
assert(c2(json.getArr, s, "a") == null and c2(json.getArr, d, "s") == null)
```

## String escaping and `\uXXXX` hex escapes

```babble
def tricky = "\"\\\b\f\n\r\t\u0001\u001f/\u00e9"
def esc = json.escapeString(tricky)
assert(json.asStr(json.parse(esc))! == tricky)
assert(json.asStr(json.parse("\"\\/\\u0041\\u00af\\u00AF\""))! == "/A\u00af\u00af")
```

## Pre-serialized `JsonObjFromMap` and `JsonArrFromList` builders

```babble
assert(json.stringify(json.JsonObjFromMap(map())) == "{}" and json.stringify(json.JsonArrFromList(list())) == "[]")
def a = json.JsonArrFromList(list(json.JsonBool(false), json.JsonInt(2L)))
def o = json.JsonObjFromMap(map(entry("a", json.JsonInt(1L)), entry("b", a)))
def p = json.parse(json.stringify(o))!
assert(json.getInt(p, "a")! == 1 and json.getArr(p, "b")!.size() == 2)
```

## Empty `JObj` and `JArr` parsing and serialization

```babble
assert(json.asObj(json.parse("{}"))!.isEmpty() and json.asArr(json.parse("[]"))!.isEmpty())
assert(json.stringify(json.JObj(freeze(map()))) == "{}" and json.stringify(json.JArr(freeze(list()))) == "[]")
```

## Multi-entry `JObj`, `JArr`, and `JStr` `stringify` round-trip

```babble
def xs = json.JsonArr(freeze(list(json.JNULL, json.JsonBool(true), json.JsonFloat(3.5))))
def b = json.JsonObj(freeze(map(entry("k", json.JsonStr("v")), entry("x", xs))))
def r = json.parse(json.stringify(b))!
assert(json.getStr(r, "k")! == "v" and json.getArr(r, "x")!.size() == 3)
```

## Malformed JSON strings, trailing backslash, and trailing tokens

```babble
def bad = fn (s: string): bool -> (json.parse(s) == null)
assert(bad("") and bad("   ") and bad("1 2"))
assert(bad("\"unterminated") and bad("\"\\") and bad("\"\\\""))
assert(bad("\"\\q\"") and bad("\"\n\"") and bad("\"\\u12\""))
```

## Invalid `\uXXXX` hex escape range boundaries

```babble
def bad = fn (s: string): bool -> (json.parse(s) == null)
assert(bad("\"\\u00/0\"") and bad("\"\\u00:0\"") and bad("\"\\u00@0\""))
assert(bad("\"\\u00G0\"") and bad("\"\\u00`0\"") and bad("\"\\u00g0\""))
```

## Malformed JSON numbers and `long` overflow return `null`

```babble
def bad = fn (s: string): bool -> (json.parse(s) == null)
assert(bad("-") and bad("1.") and bad("1e") and bad("1e+") and bad("1E-"))
assert(bad("99999999999999999999999999999"))
```

## Leading zeros and numbers beyond the `double` range return `null`

```babble
def bad = fn (s: string): bool -> (json.parse(s) == null)
assert(bad("01") and bad("-007.5") and bad("[1, 02]"))
assert(bad("1e999") and bad("-1e999") and bad("{\"a\": 1e999}"))
assert(tag(json.parse("0")!) == "i:0" and tag(json.parse("-0.5")!) == "f:-0.5" and tag(json.parse("10")!) == "i:10")
assert(json.asFloat(json.parse("1e308"))! == 1e308 and json.asFloat(json.parse("0e0"))! == 0.0)
```

## Nesting is limited to 64 levels

```babble
def nested = fn (n: int): string -> ("[".repeat(n) + "]".repeat(n))
def objects = fn (n: int): string -> ("{\"a\":".repeat(n) + "1" + "}".repeat(n))
assert(json.parse(nested(64)) != null and json.parse(nested(65)) == null)
assert(json.parse(objects(64)) != null and json.parse(objects(65)) == null)
```

## Very deep input returns `null` and siblings do not count as nesting

```babble
assert(json.parse("[".repeat(100_000) + "]".repeat(100_000)) == null and json.parse("[".repeat(100_000)) == null)
assert(json.asArr(json.parse("[" + "[],".repeat(600) + "[]]"))!.size() == 601)
```

## Truncated and malformed JSON object syntax

```babble
def bad = fn (s: string): bool -> (json.parse(s) == null)
assert(bad("{") and bad("{1:2}") and bad("{\"a\"") and bad("{\"a\" 1}"))
assert(bad("{\"a\":") and bad("{\"a\":1") and bad("{\"a\":1,") and bad("{\"a\":1,}") and bad("{\"a\":1;}"))
```

## Truncated and malformed JSON array and literal prefixes

```babble
def bad = fn (s: string): bool -> (json.parse(s) == null)
assert(bad("[") and bad("[1") and bad("[1 2]") and bad("[1,") and bad("[1,]") and bad("@"))
assert(bad("tru") and bad("trux") and bad("fals") and bad("falsx") and bad("nul") and bad("nulx"))
```
