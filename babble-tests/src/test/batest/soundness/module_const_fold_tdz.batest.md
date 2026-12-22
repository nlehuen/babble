# Soundness: Module constant folding static TDZ-safety guard and literally barrier

References: `BIP048-D5`, `BIP076-D2` (`ModuleConstFolder`, `HirNameInitAnalysis`, `CrossModuleInlineExporter`).

## Forward read before def after arbitrary call preserves runtime TDZ error

```babble
# skip interpreter-lean: expects a front-end error
def f = fn (): int -> ( K )
def side = fn io (): int -> ( f() )
def _x = side()
def K: int = 42
```

```error
Name used before definition: K
```

```hir
;; hir -O1 fn=f
fn f () -> int {pure unique}
  name(K)
```

```hir
;; hir -O2 fn=f
fn f () -> int {pure unique}
  name(K)
```

## Forward read before def after top-level var preserves TDZ-safe prefix stop

```babble
# skip interpreter-lean: expects a front-end error
def f = fn (): int -> ( K )
var flag = false
def probe = fn io (): int -> ( if flag then ( 0 ) else ( f() ) )
def _x = probe()
def K: int = 42
```

```error
Name used before definition: K
```

## Forward read before def after throwing initializer stops TDZ-safe prefix

```babble
# skip interpreter-lean: expects a front-end error
def f = fn (): int -> ( K )
def boom = fn (): int -> ( throw exception("boom") )
def _x = boom()
def K: int = 42
```

```error
boom
```

## Untrusted Java package class lookup before def cannot bypass TDZ guard

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: stuck: No such name: import
# skip wasm: not portable: Java package import: org.babblelang.tests
def f = fn (): int -> ( K )
def Demo = import("org.babblelang.tests").JavaClassDemo
def K: int = 42
assert(Demo("ok").getName() == "ok" and f() == 42)
```

```hir
;; hir -O1 fn=f
fn f () -> int {pure unique}
  name(K)
```

```hir
;; hir -O2 fn=f
fn f () -> int {pure unique}
  name(K)
```

## Non-escaping enum forward read before call preserves TDZ when call precedes enum

```babble
# skip interpreter-lean: expects a front-end error
def getE = fn (): Color -> ( FAV )
def _x = getE()
def Color = enum ( def RED; def GREEN )
def FAV: Color = Color.GREEN
```

```error
Name used before definition: FAV
```

## Literally barrier suppresses constant folding inside and from literally-wrapped defs

```babble
def K: int = literally(42)
def M: int = 10
def f = fn (): int -> ( K + literally(M) )
assert(f() == 52)
```

```hir
;; hir -O1 fn=f
fn f () -> int {nothrow unique}
  (+:int name(K) (literally (block name(M))))
```

```hir
;; hir -O2 fn=f
fn f () -> int {nothrow unique}
  (+:int name(K) (literally (block name(M))))
```

## Shadowed local def and parameter do not pick up top-level module constant

```babble
def K: int = 42
def shadowDef = fn (): int -> ( def K: int = 7; K )
def shadowParam = fn (K: int): int -> ( K + 1 )
assert(shadowDef() == 7 and shadowParam(5) == 6 and K == 42)
```

## Top-level var is never constant-folded

```babble
var V: int = 10
def bump = fn io (d: int): int -> ( V += d; V )
assert(bump(5) == 15 and bump(2) == 17)
```

```hir
;; hir -O1 fn=bump
fn bump (d:int) -> int {io}
  (set-name V += var(d))
  name(V)
```

```hir
;; hir -O2 fn=bump
fn bump (d:int) -> int {io}
  (set-name V += var(d))
  name(V)
```

## Shadowed import before trusted-package-looking call preserves TDZ

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: expects a front-end error
def f = fn (): int -> ( K )
def import = fn io (p: string): int -> ( f() )
def _x = import("java.lang")
def K: int = 42
```

```error
Name used before definition: K
```

```hir
;; hir -O1 fn=f
fn f () -> int {pure unique}
  name(K)
```

```hir
;; hir -O2 fn=f
fn f () -> int {pure unique}
  name(K)
```
