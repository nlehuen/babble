# Standard Library: `std/collections` `Trie`, `MutableTrie`, and `DaTrie`

Covers `Trie of V`, `MutableTrie of V`, `DaTrie of V`, `trie`, and `trieFrom`: CESU-8 encoding, `BASE`/`CHECK`/`TAIL` splits, relocation, pruning, auto-compaction, `compact()`, prefix and longest/common-prefix queries, Unicode/NUL/empty-string edge cases, nullable values, and fail-fast lazy iteration.

```babble
;; babble preamble
def col = import("std/collections")
def throws = fn io (f: fn io (): any?): bool -> (var ok = false; try (f()) catch _ then (ok = true); ok)
def keysOf = fn (xs: Iterable of string): mut unique list of string -> (def out = list of string (); for k in xs then (out.add(k)); out)
def eKeys = fn of V (xs: Iterable of (col.MapEntry of (string, V))): mut unique list of string -> (def out = list of string (); for e in xs then (out.add(e.key)); out)
def eVals = fn of V (xs: Iterable of (col.MapEntry of (string, V))): mut unique list of V -> (def out = list of V (); for e in xs then (out.add(e.value)); out)
def mkTrie = fn (ks: list of string): mut shared col.DaTrie of int -> (def t = col.trie of int(); var i = 0; for k in ks then (t.put(k, i); i += 1); t)
```

```skip
interpreter-lean: unsupported: 'list'
```

## Empty `DaTrie`, `Trie`/`MutableTrie` polymorphism, `clear`, and `compact`

```babble
def r = col.trie of int()
def mt: mut col.MutableTrie of int = r
def ro: col.Trie of int = mt
assert(ro.size() == 0 and ro.isEmpty() and not ro.containsKey("a"))
assert(ro.get("a") == null and ro.getOrDefault("a", 42) == 42)
assert(ro.firstKey() == null and ro.lastKey() == null and not ro.hasPrefix(""))
assert(ro.longestPrefixOf("a") == null and mt.remove("a") == null)
r.compact(); mt.clear()
```

## Empty `DaTrie` iterables

```babble
def ro: col.Trie of int = col.trie of int()
assert(eKeys(ro).size() == 0 and eKeys(ro.entriesWithPrefix("")).size() == 0)
assert(keysOf(ro.keysWithPrefix("a")).size() == 0 and eKeys(ro.commonPrefixesOf("abc")).size() == 0)
assert(not ro.containsKey("") and ro.get("") == null and not ro.hasPrefix("a"))
assert(ro.longestPrefixOf("") == null)
```

## `put`, overwrite, and `TAIL` splits (`separate`)

```babble
def t = mkTrie(list("abcdef", "abcxyz", "abc", "ab", "a", "abcx", "abcxy", "z"))
assert(t.size() == 8 and t.get("abcdef")! == 0 and t.getOrDefault("abc", -1) == 2)
assert(t.getOrDefault("d", -1) == -1 and t.put("abcdef", 11)! == 0 and t.put("abc", 33)! == 2)
assert(t.firstKey()! == "a" and t.lastKey()! == "z")
assert(eKeys(t) == list("a", "ab", "abc", "abcdef", "abcx", "abcxy", "abcxyz", "z"))
```

## `remove` pruning, bound tightening, and free-slot recycling

```babble
def t = mkTrie(list("a", "ab", "abc", "abcdef", "abcx", "abcxy", "abcxyz", "z"))
assert(t.remove("miss") == null and t.remove("a")! == 0 and t.firstKey()! == "ab")
assert(t.remove("z")! == 7 and t.lastKey()! == "abcxyz")
for p in list("abcx", "abcxy", "abcxyz", "abcdef", "abc", "ab") then (assert(t.remove(p) != null))
assert(t.isEmpty() and t.put("ok", 9) == null and t.get("ok")! == 9)
```

## Empty string `""`, NUL bytes `'\0'`, and nullable `V` values

```babble
def t = col.trie of (int?)()
t.put("", null); t.put("\u0000", 1); t.put("a\u0000", null); t.put("a", 5)
assert(t.containsKey("") and t.get("") == null and t.getOrDefault("", 99) == null)
assert(t.containsKey("a\u0000") and t.getOrDefault("absent", 99)! == 99)
assert(t.put("", 0) == null and t.get("")! == 0 and t.firstKey()! == "" and t.lastKey()! == "a\u0000")
```

## Empty string and NUL ordering, prefix search, and removal

```babble
def t = mkTrie(list("", "\u0000", "\u0000\u0000", "\u0000a", "a", "a\u0000"))
assert(eKeys(t) == list("", "\u0000", "\u0000\u0000", "\u0000a", "a", "a\u0000"))
assert(keysOf(t.keysWithPrefix("\u0000")) == list("\u0000", "\u0000\u0000", "\u0000a"))
assert(t.longestPrefixOf("\u0000ab")!.key == "\u0000a" and t.remove("")! == 0 and t.firstKey()! == "\u0000")
```

## Empty string and NUL `commonPrefixesOf`

```babble
def t = mkTrie(list("", "\u0000", "\u0000\u0000", "\u0000a"))
assert(eKeys(t.commonPrefixesOf("\u0000ab")) == list("", "\u0000", "\u0000a"))
```

## Prefix queries (`hasPrefix`, `entriesWithPrefix`) and re-iteration

```babble
def t = mkTrie(list("apple", "app", "application", "apricot", "banana"))
assert(t.hasPrefix("") and t.hasPrefix("app") and t.hasPrefix("applic") and t.hasPrefix("application"))
assert(not t.hasPrefix("applications") and not t.hasPrefix("applicx") and not t.hasPrefix("z"))
def a = t.entriesWithPrefix("app")
assert(eKeys(a) == list("app", "apple", "application") and eVals(a) == list(1, 0, 2))
```

## Prefix tail misses, re-iteration, and lazy `std/func` composition

```babble
def t = mkTrie(list("apple", "app", "application", "apricot", "banana"))
def a = t.entriesWithPrefix("app")
assert(eKeys(a) == list("app", "apple", "application") and eKeys(a) == list("app", "apple", "application"))
assert(keysOf(t.keysWithPrefix("applic")) == list("application"))
assert(keysOf(t.keysWithPrefix("applications")).size() == 0 and keysOf(t.keysWithPrefix("applicx")).size() == 0)
```

## `std/func` composition over `DaTrie` and `keysWithPrefix`

```babble
def f = import("std/func")
def t = mkTrie(list("apple", "app", "application", "apricot", "banana"))
assert(keysOf(t.keysWithPrefix("application")) == list("application"))
assert(f.filter(t.keysWithPrefix("ap"), fn (s: string): bool -> (s.length() <= 5)) == list("app", "apple"))
def ft = freeze(col.trieFrom(t))
assert(eKeys(f.seq(ft).take(2)) == list("app", "apple"))
```

## `longestPrefixOf` and `commonPrefixesOf` on ASCII keys

```babble
def t = mkTrie(list("", "a", "ab", "abcd"))
assert(t.longestPrefixOf("abcdef")!.key == "abcd" and t.longestPrefixOf("abcdef")!.value == 3)
assert(t.longestPrefixOf("abc")!.key == "ab" and t.longestPrefixOf("xyz")!.key == "")
assert(eKeys(t.commonPrefixesOf("ab")) == list("", "a", "ab"))
t.remove("")
assert(t.longestPrefixOf("a")!.key == "a" and t.longestPrefixOf("z") == null)
```

## Multi-byte 2-byte CESU-8 prefix matching

```babble
def t = mkTrie(list("é", "éa", "éé"))
assert(not t.isEmpty() and t.longestPrefixOf("éab")!.key == "éa" and t.longestPrefixOf("éé!")!.key == "éé")
assert(t.longestPrefixOf("éz")!.key == "é" and eKeys(t.commonPrefixesOf("éab")) == list("é", "éa"))
```

## Multi-byte 3-byte CESU-8 prefix matching

```babble
def t = mkTrie(list("中", "中国", "中国人", "中x"))
assert(t.longestPrefixOf("中国人!")!.key == "中国人" and t.longestPrefixOf("中国a")!.key == "中国")
assert(t.longestPrefixOf("中y")!.key == "中" and t.longestPrefixOf("中x!")!.key == "中x")
assert(eKeys(t.commonPrefixesOf("中国人!")) == list("中", "中国", "中国人"))
```

## Multi-byte single-tail mismatches

```babble
def t = mkTrie(list("éé", "éè", "中国", "中园", "中a"))
assert(t.longestPrefixOf("é") == null and t.longestPrefixOf("éa") == null and t.longestPrefixOf("中") == null)
assert(t.get("éê") == null and t.get("éΩ") == null and t.get("中图") == null and t.get("中曰") == null)
assert(t.get("éé")! == 0 and t.get("中国")! == 2 and t.get("Ω") == null and t.get("日") == null)
```

## Multi-byte mid-char transitions and tail mismatches

```babble
def t = mkTrie(list("éa", "èa", "Ωa", "中a", "串a", "日a"))
assert(t.get("êa") == null and t.get("é") == null and t.get("中") == null and t.get("国a") == null)
def s = mkTrie(list("aé", "a中"))
assert(s.get("aè") == null and s.get("aΩ") == null and s.get("a国") == null and s.get("a串") == null)
assert(s.get("aé")! == 0 and s.get("a中")! == 1 and s.longestPrefixOf("aé!")!.key == "aé")
```

## Emoji surrogate pairs prefix matching

```babble
def r = "\ud83d\ude80"; def rf = "\ud83d\ude80\ud83d\udd25"
def t = mkTrie(list(r, rf))
assert(t.longestPrefixOf(rf + "!")!.key == rf and t.longestPrefixOf(r + "z")!.key == r)
assert(eKeys(t.commonPrefixesOf(rf + "!")) == list(r, rf))
```

## Unicode CESU-8 ordering parity with `string.compareTo` including lone surrogates

```babble
def ks = list("\ud83d\ude80", "\udfff", "\ud800", "\ud800a", "\uffff", "中", "Ω", "é", "z", "a", "\u0000", "")
def t = mkTrie(ks)
def got = eKeys(t)
assert(got.size() == ks.size() and t.firstKey()! == got.get(0) and t.lastKey()! == got.get(got.size() - 1))
var i = 1; while i < got.size() then (assert(got.get(i - 1).compareTo(got.get(i)) < 0); i += 1)
for k in ks then (assert(t.containsKey(k)))
```

## Deep keys (> 50 bytes) growing DFS stack, key buffer, and boundary buffers

```babble
def t = col.trie of int()
var deep = ""; var i = 0; while i < 50 then (deep = deep + "a"; i += 1)
t.put(deep, 0)
assert(t.firstKey()! == deep and t.lastKey()! == deep and keysOf(t.keysWithPrefix(deep)) == list(deep))
t.put(deep + "1", 1); t.put(deep + "2", 2)
assert(eKeys(t) == list(deep, deep + "1", deep + "2") and t.longestPrefixOf(deep + "2x")!.key == deep + "2")
```

## Relocation, churn, and explicit `compact()`

```babble
def t = col.trie of int()
def pf = list("alpha", "beta", "gamma", "delta", "eps", "zeta", "eta", "theta")
var n = 0; while n < 90 then (t.put(pf.get(n mod 8) + "_" + string(n) + "_t", n); n += 1)
n = 0; while n < 90 then (if (n mod 2) == 0 then (t.remove(pf.get(n mod 8) + "_" + string(n) + "_t")); n += 1)
def b = eKeys(t); t.compact(); assert(t.size() == b.size() and eKeys(t) == b)
```

## Tail-pool auto-compaction under heavy churn

```babble
def t = col.trie of int()
var n = 0; while n < 60 then (t.put("p_" + string(n) + "_long_suffix_payload_" + string(n), n); n += 1)
n = 0; while n < 50 then (t.remove("p_" + string(n) + "_long_suffix_payload_" + string(n)); n += 1)
n = 60; while n < 120 then (t.put("q_" + string(n) + "_more_long_suffix_data", n); n += 1)
assert(t.size() == 70 and t.get("q_119_more_long_suffix_data")! == 119)
```

## Bulk construction via `trieFrom` (empty, single, unsorted, duplicates)

```babble
def es: mut list of (col.MapEntry of (string, int)) = list()
assert(col.trieFrom(es).isEmpty() and col.trieFrom(list(col.MapEntry("one", 1))).get("one")! == 1)
var i = 19; while i >= 0 then (es.add(col.MapEntry("k_" + string(i), i)); i -= 1)
es.add(col.MapEntry("k_5", 555)); es.add(col.MapEntry("", -1))
def b = col.trieFrom(es); assert(b.size() == 21 and b.get("k_5")! == 555 and b.get("")! == -1)
```

## Bulk construction via `trieFrom` growing work stacks (> 16 branches) and round-trip

```babble
def es: mut list of (col.MapEntry of (string, int)) = list()
var i = 0; while i < 20 then (def p = string(char(97 + i)); es.add(col.MapEntry(p + "1", i)); es.add(col.MapEntry(p + "2", i)); i += 1)
def b = col.trieFrom(es)
assert(b.size() == 40 and b.firstKey()! == "a1" and b.lastKey()! == "t2" and eKeys(col.trieFrom(b)) == eKeys(b))
```

## Fail-fast `ConcurrentModificationException` on trie iterators

```babble
def t = mkTrie(list("a", "ab", "b"))
def it1 = t.iterator(); assert(it1.hasNext() and it1.next().key == "a")
t.put("c", 4); assert(throws(fn io (): any? -> (it1.next())))
def it2 = t.keysWithPrefix("a").iterator(); t.remove("c"); assert(throws(fn io (): any? -> (it2.next())))
def it3 = t.commonPrefixesOf("ab").iterator(); t.compact(); assert(throws(fn io (): any? -> (it3.next())))
```

## Iterator exhaustion throws on `iterator`, `keysWithPrefix`, and `commonPrefixesOf`

```babble
def t = mkTrie(list("a", "ab"))
def it = t.iterator(); while it.hasNext() then (it.next())
assert(not it.hasNext() and throws(fn io (): any? -> (it.next())))
def kit = t.keysWithPrefix("z").iterator()
assert(not kit.hasNext() and throws(fn io (): any? -> (kit.next())))
def cpit = t.commonPrefixesOf("z").iterator()
assert(not cpit.hasNext() and throws(fn io (): any? -> (cpit.next())))
```
