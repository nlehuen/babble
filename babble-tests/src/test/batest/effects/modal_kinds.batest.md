# Deep immutability by mode crossing: one cached modal kind per record, shared by the type

checker and the effect checker. A record crosses what its fields' types cross; a generic
record, or a Java class the axioms call immutable (Optional), what its type arguments cross.
References: BIP027-I5 (ModalKindTable, docs/design/06-archived/bip027_tackling-complexity-in-the-compiler.md §3.3), BIP016, BIP019

```babble
# babble preamble
def Box = class (var v: int)
def Pair of (A, B) = record (a: A, b: B)
def Node = record (v: int, next: Node?)
def Holder = class (var x: any?)
```

```skip
interpreter-lean: expects a front-end error; unsupported: 'is'; unsupported: 'as'; stuck: No such name: java
```

## Case 1

```babble
def keep = fn (h: mut Holder, p: Pair of (int, string)) -> ( h.x = p )
def hh = Holder(null)
keep(hh, Pair(1, "a"))
assert(hh.x is Pair)
```

## Error: Borrowed parameter p escapes via field .x: mark parameter as shared p

```babble
# skip babblebabble: expects a front-end error
def keep = fn (h: mut Holder, p: Pair of (int, Box)) -> ( h.x = p )
```

```diagnostic
error[E0304]: Borrowed parameter p escapes via field .x: mark parameter as shared p
  --> <input>:5:59
   |
 5 | def keep = fn (h: mut Holder, p: Pair of (int, Box)) -> ( h.x = p )
   |                                                           ^^^^^^^

error[E0306]: Cannot transfer const borrowed to const shared (field .x)
  --> <input>:5:59
   |
 5 | def keep = fn (h: mut Holder, p: Pair of (int, Box)) -> ( h.x = p )
   |                                                           ^^^^^^^
```

## A recursive record crosses: its kind assumes itself while it is computed.

```babble
def keep = fn (h: mut Holder, n: Node) -> ( h.x = n )
def hh = Holder(null)
keep(hh, Node(1, Node(2, null)))
assert((hh.x as Node).next!.v == 2)
```

## The effect checker reads an immutable Java class's type arguments too.

```babble
# skip babblebabble: expects a front-end error
def f = fn (o: java.util.Optional of Box): int -> (
    o.get().v = 1
    1
)
```

```diagnostic
error[E0303]: Cannot mutate parameter o (field assignment .v): mark parameter as mut o
  --> <input>:6:5
   |
 6 |     o.get().v = 1
   |     ^^^^^^^^^^^^^

error[E0306]: Cannot assign to field .v through const borrowed reference
  --> <input>:6:5
   |
 6 |     o.get().v = 1
   |     ^^^^^^^^^^^^^
```

## Case 5

```babble
# skip babblebabble: uses Java classes
# skip wasm: not portable: java.util.Optional.of
def keep = fn (h: mut Holder, o: java.util.Optional of int) -> ( h.x = o )
def hh = Holder(null)
keep(hh, java.util.Optional.of(1))
assert(hh.x != null)
```
