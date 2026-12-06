# Jailbreak: opt R5 std/collections DaTrie stale entriesWithPrefix view crashes or leaks stale data

<!-- Surface: opt (R5) | Severity: S1 (ArrayIndexOutOfBoundsException / missing ConcurrentModificationException) | Repro: POST /crib?modes=all&fresh=true -->

## Iterating entriesWithPrefix view after remove must throw ConcurrentModificationException

```babble
def col = import("std/collections")
def t = col.trie of int ()
t.put("apple", 1)
t.put("apricot", 2)
def view = t.entriesWithPrefix("ap")
t.remove("apple")
t.remove("apricot")
def it = view.iterator()
discard(it.hasNext())
```

```error
ConcurrentModificationException
```

## Iterating entriesWithPrefix view after clear must throw ConcurrentModificationException

```babble
def col = import("std/collections")
def t = col.trie of int ()
t.put("apple", 1)
t.put("apricot", 2)
def view = t.entriesWithPrefix("ap")
t.clear()
def it = view.iterator()
discard(it.hasNext())
```

```error
ConcurrentModificationException
```
