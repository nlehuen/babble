# Cross-function module scalar, string, null, and enum constant folding

References: `BIP064-D5`, `BIP076-D2` (`ModuleConstFolder`, `HirNameInitAnalysis`, `CrossModuleInlineExporter`, `DispatchTargetDeriver`).

```babble
# babble module=const_defs.ba
export def Palette = enum ( def RED; def GREEN; def BLUE )
export def K_F16: float16 = 1.5f16
export def K_BF16: bfloat16 = 2.5bf16
export def K_STR: string = "kv"
export def K_NULL: null = null
export def K_ENUM: Palette = Palette.GREEN
export def K_ENUM_ALIAS: Palette = K_ENUM
export def K_NULLABLE: int? = 42
```

## Intra-module scalar, half-float, string, null, and enum def folding across functions

```babble
# skip interpreter-lean: unsupported: float16 and bfloat16 scalars
def Palette = enum ( def RED; def GREEN )
def K_INT: int = 64
def K_F16: float16 = 1.5f16
def K_BF16: bfloat16 = 2.5bf16
def K_STR: string = "ok"
def K_NULL: null = null
def K_ENUM: Palette = Palette.GREEN
def f = fn (): string -> (
    K_STR + ":" + K_INT + ":" + K_F16 + ":" + K_BF16 + ":" + (if K_NULL == null then ("n") else ("x")) + ":" + K_ENUM.name
)
assert(f() == "ok:64:1.5:2.5:n:GREEN")
```

```hir
;; hir -O0 fn=f
fn f () -> obj {nothrow unique}
  (+:obj (+:obj (+:obj (+:obj (+:obj (+:obj (+:obj (+:obj (+:obj (+:obj name(K_STR) ":") name(K_INT)) ":") name(K_F16)) ":") name(K_BF16)) ":") (if (==:bool name(K_NULL) null) (block "n") (block "x"))) ":") (enum-op.name name(K_ENUM)))
```

```hir
;; hir -O1 fn=f
fn f () -> obj {nothrow unique}
  (+:obj (+:obj (+:obj (+:obj (+:obj (+:obj (+:obj (+:obj "ok:" 64:int) ":") 1.5:float16) ":") 2.5:bfloat16) ":") (if (==:bool null null) "n" "x")) ":GREEN")
```

```hir
;; hir -O2 fn=f
fn f () -> obj {nothrow unique}
  (+:obj (+:obj (+:obj (+:obj (+:obj (+:obj (+:obj (+:obj "ok:" 64:int) ":") 1.5:float16) ":") 2.5:bfloat16) ":") (if (==:bool null null) "n" "x")) ":GREEN")
```

## Header trusted Java package import chain before scalar def preserves constant folding

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: stuck: No such name: import
# skip wasm: not portable: Java package import: java.lang
def math = import("std/math")
def jl = import("java.lang")
def MathCls = jl.Math
def DirectCls = import("java.lang").StrictMath
def KV_PAGE_SIZE: int = 64
def f = fn (x: int): int -> ( x * KV_PAGE_SIZE + math.max(0, 1) + MathCls.abs(-1) + int(DirectCls.min(1, 2)) )
assert(f(2) == 131)
```

```hir
;; hir -O0 fn=f
fn f (x:int) -> int {nothrow unique}
  (+:int (+:int (+:int (*:int var(x) name(KV_PAGE_SIZE)) (call-fn std/math#max$0 0:int 1:int)) (jcall Math.abs -1:int)) (proven-convert[int] (jcall StrictMath.min 1:int 2:int)))
```

```hir
;; hir -O1 fn=f
fn f (x:int) -> int {nothrow unique}
  (+:int (+:int (+:int (*:int var(x) 64:int) 1:int) (jcall Math.abs -1:int)) (proven-convert[int] (jcall StrictMath.min 1:int 2:int)))
```

```hir
;; hir -O2 fn=f
fn f (x:int) -> int {nothrow unique}
  (+:int (+:int (*:int var(x) 64:int) 2:int) (proven-convert[int] (jcall StrictMath.min 1:int 2:int)))
```

## Folded pure top-level initializer in header prefix propagates intra-module

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: stuck: No such name: java
def f = fn (): int -> ( K )
def K = java.lang.Math.abs(-19) + 1
assert(f() == 20)
```

```hir
;; hir -O0 fn=f
fn f () -> int {pure unique}
  name(K)
```

```hir
;; hir -O1 fn=f
fn f () -> int {nothrow unique}
  20:int
```

```hir
;; hir -O2 fn=f
fn f () -> int {nothrow unique}
  20:int
```

## Cross-module half-float, string, null, and enum constant folding with -O2 gating and nullable preservation

```babble
# skip interpreter-lean: virtual modules
def m = import("const_defs.ba")
def f = fn (): string -> (
    m.K_STR + ":" + m.K_F16 + ":" + m.K_BF16 + ":" + (if m.K_NULL == null then ("n") else ("x")) + ":" + m.K_ENUM_ALIAS.name + ":" + (if m.K_NULLABLE != null then ("y") else ("z"))
)
assert(f() == "kv:1.5:2.5:n:GREEN:y")
```

```hir
;; hir -O0 fn=f
fn f () -> obj {nothrow unique}
  (+:obj (+:obj (+:obj (+:obj (+:obj (+:obj (+:obj (+:obj (+:obj (+:obj (export name(m).K_STR) ":") (export name(m).K_F16)) ":") (export name(m).K_BF16)) ":") (if (==:bool (export name(m).K_NULL) null) (block "n") (block "x"))) ":") (enum-op.name (export name(m).K_ENUM_ALIAS))) ":") (if (!=:bool (export name(m).K_NULLABLE) null) (block "y") (block "z")))
```

```hir
;; hir -O1 fn=f
fn f () -> obj {nothrow unique}
  (+:obj (+:obj (+:obj (+:obj (+:obj (+:obj (+:obj (+:obj (+:obj "kv:" 1.5:float16) ":") 2.5:bfloat16) ":") (if (==:bool (export name(m).K_NULL) null) "n" "x")) ":") (enum-op.name (export name(m).K_ENUM_ALIAS))) ":") (if (!=:bool (export name(m).K_NULLABLE) null) "y" "z"))
```

```hir
;; hir -O2 fn=f
fn f () -> obj {nothrow unique}
  (+:obj (+:obj (+:obj (+:obj (+:obj (+:obj (+:obj "kv:" 1.5:float16) ":") 2.5:bfloat16) ":") (if (==:bool null null) "n" "x")) ":GREEN:") (if (!=:bool (export name(m).K_NULLABLE) null) "y" "z"))
```

## Cross-module enum value identity and null sentinel returned directly

```babble
# skip interpreter-lean: virtual modules
def m = import("const_defs.ba")
def pick = fn (): m.Palette -> ( m.K_ENUM_ALIAS )
def nil = fn (): null -> ( m.K_NULL )
assert(pick() == m.Palette.GREEN and pick().ordinal == 1 and nil() == null)
```

```hir
;; hir -O0 fn=pick
fn pick () -> obj {nothrow unique}
  (export name(m).K_ENUM_ALIAS)
```

```hir
;; hir -O1 fn=pick
fn pick () -> obj {nothrow unique}
  (export name(m).K_ENUM_ALIAS)
```

```hir
;; hir -O2 fn=pick
fn pick () -> obj {nothrow unique}
  (enum-const Palette.GREEN#1)
```
