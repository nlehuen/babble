# Jailbreak: ownership O2 MemberReadEffectAnalyzer passes TypeVar to List<String>.indexOf

<!-- Surface: ownership (O2) | Severity: S2 (generic field capability lookup always returns -1, breaking mut Outer of (mut Inner)) | Repro: POST /crib?modes=all&fresh=true -->

`MemberReadEffectAnalyzer.resolveMemberFieldCapability` (`line 215`) calls
`inst.descriptor().typeParameters.indexOf(tv)` passing a `Type.TypeVar` into a `List<String>`,
which always returns `-1` (flagged by SpotBugs `GC_UNRELATED_TYPES` and ErrorProne
`CollectionIncompatibleType`). As a result, `BIP053-D11` generic field capability resolution is
dead code and `o.item` on `mut Outer of (mut Inner)` degrades to `const shared`.

## Reading a generic mut field from mut Outer of (mut Inner) must allow field mutation

```babble
def Inner = class (var v: int) ()
def Outer of T = class (var item: T) ()
def f = fn (o: mut Outer of (mut Inner)): int -> (
    def i = o.item
    i.v = 42
    i.v
)
def o = Outer of (mut Inner)(Inner(1))
assert(f(o) == 42 and o.item.v == 42)
```
