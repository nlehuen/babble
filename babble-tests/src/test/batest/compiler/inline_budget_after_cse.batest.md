# Inline budget of callees after common-subexpression elimination

References: `BIP014-I2`, `BIP014-I4` (`InlinePass`, 35-node budget), `HirAeGraphPass` (`$cse` temporaries).

At `-O2`, `HirAeGraphPass` runs before `InlinePass` and hoists each repeated subexpression of a callee into a `$cse` temporary: one `def`, then a read at every use. `InlinePass.scanCalleeBody` measures such a temporary as the expression it replaced (the `def` is free and each read costs the shared expression), so a callee measures the same before and after CSE, and `-O1` and `-O2` inline the same callees. Charging the temporaries as extra nodes made a 3D cross product, 28 nodes before CSE, measure 37 and stay a call at `-O2` only.

```babble
;; babble module=vec_mod.ba
export def ExtVec = record (x: double, y: double, z: double) (
    def cross = fn (v: ExtVec): ExtVec -> (
        ExtVec(this.y * v.z - this.z * v.y, this.z * v.x - this.x * v.z, this.x * v.y - this.y * v.x)
    )
)
```

```babble
;; babble preamble
def V = record (x: double, y: double, z: double) (
    ;; 28 nodes; every field is read twice, so -O2 CSE gives it 6 temporaries.
    def cross = fn (v: V): V -> (
        V(this.y * v.z - this.z * v.y, this.z * v.x - this.x * v.z, this.x * v.y - this.y * v.x)
    )
    ;; 39 nodes: over the budget before CSE too.
    def mix = fn (v: V): double -> (
        this.x * v.y + this.y * v.z + this.z * v.x + this.x * v.z +
            this.y * v.x + this.z * v.y + this.x * v.x + this.y * v.y
    )
)

;; Same 28-node shape as V.cross, with integer divisions that can throw.
def I3 = record (x: int, y: int, z: int) (
    def ratio = fn (v: I3): I3 -> (
        I3(this.y // v.z - this.z // v.y, this.z // v.x - this.x // v.z, this.x // v.y - this.y // v.x)
    )
)
```

## A record method that CSE rewrites is inlined at -O2 as at -O1

Once `cross` is inlined, only the `z` component it builds is computed.

```babble
def crossZ = fn (a: V, b: V): double -> (a.cross(b).z)
assert(crossZ(V(1.0, 0.0, 0.0), V(0.0, 1.0, 0.0)) == 1.0)
assert(crossZ(V(2.0, 3.0, 5.0), V(7.0, 11.0, 13.0)) == 1.0)
```

```hir
;; hir -O0 fn=crossZ
fn crossZ (a:obj, b:obj) -> double {nothrow unique}
  (get-field (call-method var(a).cross var(b)).z)
```

```hir
;; hir -O1 fn=crossZ
fn crossZ (a:obj, b:obj) -> double {nothrow unique}
  (-:double (*:double (get-field var(a).x) (get-field var(b).y)) (*:double (get-field var(a).y) (get-field var(b).x)))
```

```hir
;; hir -O2 fn=crossZ
fn crossZ (a:obj, b:obj) -> double {nothrow unique}
  (block
    (def $cse0 (get-field var(a).x))
    (def $cse1 (get-field var(b).y))
    (def $cse2 (get-field var(a).y))
    (def $cse3 (get-field var(b).x))
    (-:double (*:double var($cse0) var($cse1)) (*:double var($cse2) var($cse3))))
```

## A record method imported from another module is measured the same way

Cross-module inlining exports the callee after its own module's CSE, and applies the same budget.

```babble
;; skip interpreter-lean: virtual modules
def ExtVec = import("vec_mod.ba").ExtVec
def crossZ = fn (a: ExtVec, b: ExtVec): double -> (a.cross(b).z)
assert(crossZ(ExtVec(2.0, 3.0, 5.0), ExtVec(7.0, 11.0, 13.0)) == 1.0)
```

```hir
;; hir -O0 fn=crossZ
fn crossZ (a:obj, b:obj) -> double {nothrow unique}
  (get-field (call-method var(a).cross var(b)).z)
```

```hir
;; hir -O1 fn=crossZ
fn crossZ (a:obj, b:obj) -> double {nothrow unique}
  (-:double (*:double (get-field var(a).x) (get-field var(b).y)) (*:double (get-field var(a).y) (get-field var(b).x)))
```

```hir
;; hir -O2 fn=crossZ
fn crossZ (a:obj, b:obj) -> double {nothrow unique}
  (block
    (def $cse0 (get-field var(a).x))
    (def $cse1 (get-field var(b).y))
    (def $cse2 (get-field var(a).y))
    (def $cse3 (get-field var(b).x))
    (-:double (*:double var($cse0) var($cse1)) (*:double var($cse2) var($cse3))))
```

## A method over the budget before CSE stays a call after CSE

Without charging each `$cse` read for the field load it replaced, `mix` would measure 24 nodes after CSE and be inlined at `-O2` only.

```babble
def mixed = fn (a: V, b: V): double -> (a.mix(b))
assert(mixed(V(1.0, 2.0, 3.0), V(1.0, 1.0, 1.0)) == 15.0)
```

```hir
;; hir -O0 fn=mixed
fn mixed (a:obj, b:obj) -> double {nothrow unique}
  (call-method var(a).mix var(b))
```

```hir
;; hir -O1 fn=mixed
fn mixed (a:obj, b:obj) -> double {nothrow unique}
  (call-method var(a).mix var(b))
```

```hir
;; hir -O2 fn=mixed
fn mixed (a:obj, b:obj) -> double {nothrow unique}
  (call-method var(a).mix var(b))
```

## Components dropped after inlining a CSE'd callee still throw

`ratioZ` reads only `z`, which divides by `b.y` and `b.x`; a zero `b.z` is only a divisor of the `x` and `y` components that projection drops, and `x // 0` must still fail.

```babble
def ratioZ = fn (a: I3, b: I3): int -> (a.ratio(b).z)
assert(ratioZ(I3(6, 4, 9), I3(2, 2, 3)) == 1)
println(ratioZ(I3(6, 4, 9), I3(2, 2, 0)))
```

```error
java.lang.ArithmeticException: / by zero
```

```hir
;; hir -O0 fn=ratioZ
fn ratioZ (a:obj, b:obj) -> int {pure unique}
  (get-field (call-method var(a).ratio var(b)).z)
```

```hir
;; hir -O1 fn=ratioZ
fn ratioZ (a:obj, b:obj) -> int {pure unique}
  (block
    (-:int (//:int (get-field var(a).y) (get-field var(b).z)) (//:int (get-field var(a).z) (get-field var(b).y)))
    (-:int (//:int (get-field var(a).z) (get-field var(b).x)) (//:int (get-field var(a).x) (get-field var(b).z)))
    (def $sr_p0 (-:int (//:int (get-field var(a).x) (get-field var(b).y)) (//:int (get-field var(a).y) (get-field var(b).x))))
    var($sr_p0))
```

```hir
;; hir -O2 fn=ratioZ
fn ratioZ (a:obj, b:obj) -> int {pure unique}
  (block
    (def $cse0 (get-field var(a).z))
    (def $cse1 (get-field var(b).z))
    (def $cse2 (get-field var(a).x))
    (def $cse3 (get-field var(b).y))
    (def $cse4 (get-field var(a).y))
    (def $cse5 (get-field var(b).x))
    (block
      (-:int (//:int var($cse4) var($cse1)) (//:int var($cse0) var($cse3)))
      (-:int (//:int var($cse0) var($cse5)) (//:int var($cse2) var($cse1)))
      (def $sr_p0 (-:int (//:int var($cse2) var($cse3)) (//:int var($cse4) var($cse5))))
      var($sr_p0)))
```
