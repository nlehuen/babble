# Layer 1 `std/json` RFC 8259 Parser, Serializer, and `sealed interface JsonVal` (`BIP104-I2`)

Covers `std/json` parsing, serialization, control-character and quote escaping, typed accessors, pre-serialized `JRaw` helpers, exhaustive `match` over `sealed interface JsonVal`, and malformed input rejection.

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
```

```skip
interpreter-lean: stuck: No such name: import
```

## Exhaustive `match` over `sealed interface JsonVal` constructors

```babble
assert(tag(json.JsonNull()) == "null" and tag(json.JsonBool(true)) == "b:true")
assert(tag(json.JsonInt(42L)) == "i:42" and tag(json.JsonFloat(1.5)) == "f:1.5")
assert(tag(json.JsonStr("hi")) == "s:hi" and tag(json.JsonRaw("[]")) == "r:[]")
assert(tag(json.JsonArr(freeze(list(json.JNULL)))) == "a:1")
assert(tag(json.JsonObj(freeze(map(entry("k", json.JNULL))))) == "o:1")
```

## Parsing objects, strings, booleans, and nested containers

```babble
def doc = json.parse(" { \"name\": \"Ada\", \"ok\": true, \"xs\": [1, false, null], \"sub\": {\"k\": 9} } ")!
assert(json.isObj(doc) and json.getStr(doc, "name")! == "Ada" and json.getBool(doc, "ok")!)
assert(json.getArr(doc, "xs")!.size() == 3 and json.getInt(json.getObj(doc, "sub"), "k")! == 9)
```

## Parsing integers, floats, scientific notation, and numeric accessors

```babble
def nums = json.parse("{\"n\": -7, \"w\": 2.5e1, \"negExp\": 4e-1}")!
assert(json.getInt(nums, "n")! == -7 and json.getLong(nums, "w")! == 25L)
assert(json.getFloat(nums, "n")! == -7.0 and json.getFloat(nums, "negExp")! == 0.4)
```

## Null-safe accessors on missing keys and mismatched variants

```babble
def s = json.JsonStr("x")
assert(not json.isObj(s) and json.asObj(s) == null and json.asArr(s) == null)
assert(json.asLong(s) == null and json.asInt(s) == null and json.asFloat(s) == null and json.asBool(s) == null)
assert(json.getField(s, "a") == null and json.getObj(json.parse("{\"a\":1}"), "a") == null)
assert(json.asStr(json.JNULL) == null)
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
def rawArr = json.JsonArrFromList(list(json.JsonBool(false), json.JsonInt(2L)))
def rawObj = json.JsonObjFromMap(map(entry("a", json.JsonInt(1L)), entry("b", rawArr)))
def parsed = json.parse(json.stringify(rawObj))!
assert(json.getInt(parsed, "a")! == 1 and json.getArr(parsed, "b")!.size() == 2)
```

## Empty containers and `stringify` round-trip

```babble
assert(json.asObj(json.parse("{}"))!.isEmpty() and json.asArr(json.parse("[]"))!.isEmpty())
def built = json.JsonObj(freeze(map(entry("xs", json.JsonArr(freeze(list(json.JNULL, json.JsonBool(true), json.JsonFloat(3.25))))))))
def rt = json.parse(json.stringify(built))!
assert(json.getArr(rt, "xs")!.size() == 3)
```

## Malformed JSON strings and trailing tokens return `null`

```babble
assert(json.parse("") == null and json.parse("   ") == null and json.parse("1 2") == null)
assert(json.parse("\"unterminated") == null and json.parse("\"\\q\"") == null and json.parse("\"\\u12G4\"") == null)
assert(json.parse("\"\\u12\"") == null and json.parse("\"\n\"") == null and json.parse("\"\\\"") == null)
```

## Malformed JSON numbers return `null`

```babble
assert(json.parse("-") == null and json.parse("1.") == null)
assert(json.parse("1e") == null and json.parse("1e+") == null and json.parse("1E-") == null)
```

## Malformed JSON container syntax returns `null`

```babble
assert(json.parse("{1:2}") == null and json.parse("{\"a\" 1}") == null and json.parse("{\"a\":1") == null)
assert(json.parse("{\"a\":1;}") == null and json.parse("[1 2]") == null and json.parse("[1,") == null)
assert(json.parse("tru") == null and json.parse("fals") == null and json.parse("nul") == null and json.parse("@") == null)
```
